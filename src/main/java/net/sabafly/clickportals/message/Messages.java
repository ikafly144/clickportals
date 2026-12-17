/*
 * ClickPortals
 * Copyright (C) 2026 ikafly144
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package net.sabafly.clickportals.message;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.sabafly.clickportals.aetheryte.Aetheryte;
import net.sabafly.clickportals.aetheryte.AetheryteNetwork;
import net.sabafly.clickportals.aetheryte.AetheryteVisibility;
import net.sabafly.clickportals.dialog.WarpSortOrder;
import net.sabafly.clickportals.message.LanguageLoader.TranslationBundle;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Internationalized Adventure {@link Component} service backed by YAML + MiniMessage bundles (#13, #18, #19).
 */
public final class Messages {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final char SENTINEL_START = '\uE000';
    private static final char SENTINEL_END = '\uE001';
    private static final List<String> ARG_NAME_OWNER_COST = List.of("name", "owner", "cost");
    private static final List<String> ARG_AMOUNT = List.of("amount");

    private record TemplateCacheKey(MessageKey key, List<String> argNames) {
    }

    private sealed interface CompiledNode permits StaticNode, SlotNode, GroupNode {
        Component render(Component[] args);
    }

    private record StaticNode(Component component) implements CompiledNode {
        @Override
        public Component render(final Component[] args) {
            return component;
        }
    }

    private record SlotNode(int index, Style style) implements CompiledNode {
        @Override
        public Component render(final Component[] args) {
            final Component value = args[index];
            if (style.isEmpty()) {
                return value;
            }
            if (value instanceof TextComponent text && text.style().isEmpty() && text.children().isEmpty()) {
                return Component.text(text.content(), style);
            }
            return Component.text("", style).append(value);
        }

        Component renderDestination(final String name, final String ownerName, final Component costDisplay) {
            if (index == 0) {
                return style.isEmpty() ? Component.text(name) : Component.text(name, style);
            }
            if (index == 1) {
                return style.isEmpty() ? Component.text(ownerName) : Component.text(ownerName, style);
            }
            if (style.isEmpty()) {
                return costDisplay;
            }
            if (costDisplay instanceof TextComponent text && text.style().isEmpty() && text.children().isEmpty()) {
                return Component.text(text.content(), style);
            }
            return Component.text("", style).append(costDisplay);
        }
    }

    private record GroupNode(Component shellWithoutChildren, List<CompiledNode> children) implements CompiledNode {
        @Override
        public Component render(final Component[] args) {
            final List<Component> rendered = new ArrayList<>(children.size());
            for (final CompiledNode child : children) {
                rendered.add(child.render(args));
            }
            return shellWithoutChildren.children(rendered);
        }

        Component renderDestination(final String name, final String ownerName, final Component costDisplay) {
            final int size = children.size();
            final List<Component> rendered = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                final CompiledNode child = children.get(i);
                if (child instanceof StaticNode staticNode) {
                    rendered.add(staticNode.component());
                } else if (child instanceof SlotNode slotNode) {
                    rendered.add(slotNode.renderDestination(name, ownerName, costDisplay));
                } else if (child instanceof GroupNode groupNode) {
                    rendered.add(groupNode.renderDestination(name, ownerName, costDisplay));
                }
            }
            return shellWithoutChildren.children(rendered);
        }
    }

    private record CompiledTemplate(@Nullable CompiledNode root) {
        static final CompiledTemplate UNSUPPORTED = new CompiledTemplate(null);
    }

    private record CachedBundle(
            TranslationBundle bundle,
            Component prefixComponent,
            TagResolver prefixResolver,
            Map<MessageKey, Component> staticCache,
            Map<MessageKey, CompiledTemplate> amountTemplates,
            Map<MessageKey, CompiledTemplate> destinationLabelTemplates,
            String unknownOwnerPlain,
            String freeCostPlain
    ) {
    }

    private record State(
            Map<Locale, TranslationBundle> bundles,
            Map<Locale, CachedBundle> cachedBundles,
            Map<String, CachedBundle> cachedByLanguage,
            CachedBundle defaultFallback,
            Locale defaultLocale,
            boolean useClientLocale
    ) {
        static State create(
                final Map<Locale, TranslationBundle> rawBundles,
                final Locale rawDefaultLocale,
                final boolean useClientLocale
        ) {
            final Map<Locale, TranslationBundle> bundles = Map.copyOf(rawBundles);
            final Locale defaultLocale = LanguageLoader.normalizeLocale(rawDefaultLocale);
            final Map<Locale, CachedBundle> cached = new HashMap<>(bundles.size() * 2);
            for (final Map.Entry<Locale, TranslationBundle> entry : bundles.entrySet()) {
                cached.put(entry.getKey(), buildCachedBundle(bundles, defaultLocale, entry.getValue()));
            }
            final Map<Locale, CachedBundle> immutableCached = Map.copyOf(cached);
            final Map<String, CachedBundle> byLanguage = new HashMap<>();
            for (final Locale locale : immutableCached.keySet()) {
                final String language = locale.getLanguage();
                if (language.isEmpty() || byLanguage.containsKey(language)) {
                    continue;
                }
                final CachedBundle resolved = findByLanguage(immutableCached, language);
                if (resolved != null) {
                    byLanguage.put(language, resolved);
                }
            }
            final Map<String, CachedBundle> immutableByLanguage = Map.copyOf(byLanguage);
            final CachedBundle emptyFallback = buildCachedBundle(bundles, defaultLocale, TranslationBundle.empty());
            CachedBundle defaultFallback = immutableCached.get(defaultLocale);
            if (defaultFallback == null) {
                defaultFallback = immutableByLanguage.get(defaultLocale.getLanguage());
            }
            if (defaultFallback == null) {
                defaultFallback = immutableCached.get(Locale.US);
            }
            if (defaultFallback == null) {
                defaultFallback = emptyFallback;
            }
            return new State(
                    bundles,
                    immutableCached,
                    immutableByLanguage,
                    defaultFallback,
                    defaultLocale,
                    useClientLocale
            );
        }

        private static CachedBundle buildCachedBundle(
                final Map<Locale, TranslationBundle> bundles,
                final Locale defaultLocale,
                final TranslationBundle bundle
        ) {
            final String prefixTemplate = lookupString(bundles, defaultLocale, bundle, MessageKey.PREFIX);
            final Component prefixComponent = MINI_MESSAGE.deserialize(prefixTemplate);
            final TagResolver prefixResolver = Placeholder.component("prefix", prefixComponent);
            final String unknownOwnerTemplate = lookupString(bundles, defaultLocale, bundle, MessageKey.DIALOG_WARP_UNKNOWN_OWNER);
            final Component unknownOwnerComponent = MINI_MESSAGE.deserialize(unknownOwnerTemplate, prefixResolver);
            final String unknownOwnerPlain = PlainTextComponentSerializer.plainText().serialize(unknownOwnerComponent);
            final String freeCostTemplate = lookupString(bundles, defaultLocale, bundle, MessageKey.COST_FREE);
            final Component freeCostComponent = MINI_MESSAGE.deserialize(freeCostTemplate, prefixResolver);
            final String freeCostPlain = PlainTextComponentSerializer.plainText().serialize(freeCostComponent);
            return new CachedBundle(
                    bundle,
                    prefixComponent,
                    prefixResolver,
                    new ConcurrentHashMap<>(),
                    new ConcurrentHashMap<>(),
                    new ConcurrentHashMap<>(),
                    unknownOwnerPlain,
                    freeCostPlain
            );
        }
    }

    private volatile State state;

    /**
     * Creates a new {@link Messages} service with the given translation bundles and locale settings.
     */
    public Messages(
            final Map<Locale, TranslationBundle> bundles,
            final Locale defaultLocale,
            final boolean useClientLocale
    ) {
        this.state = State.create(bundles, defaultLocale, useClientLocale);
    }

    /**
     * Creates a {@link Messages} instance loaded from the built-in classpath bundles with {@code en_US} as default.
     */
    public static Messages defaults() {
        return defaults(Locale.US, true);
    }

    /**
     * Creates a {@link Messages} instance loaded from the built-in classpath bundles with the given settings.
     */
    public static Messages defaults(final Locale defaultLocale, final boolean useClientLocale) {
        return new Messages(LanguageLoader.loadBundledOnly(null), defaultLocale, useClientLocale);
    }

    /**
     * Loads translations from {@code langDir} (copying bundled files if missing) and creates a {@link Messages} instance.
     */
    public static Messages load(
            final Path langDir,
            final Locale defaultLocale,
            final boolean useClientLocale,
            final Logger logger
    ) {
        final Map<Locale, TranslationBundle> bundles = LanguageLoader.loadDirectory(langDir, logger);
        return new Messages(bundles, defaultLocale, useClientLocale);
    }

    /**
     * Reloads translation bundles and locale settings atomically from {@code langDir} without modifying files on disk.
     */
    public void reload(
            final Path langDir,
            final Locale defaultLocale,
            final boolean useClientLocale,
            final Logger logger
    ) {
        final Map<Locale, TranslationBundle> bundles = LanguageLoader.loadDirectory(langDir, logger, false);
        this.state = State.create(bundles, defaultLocale, useClientLocale);
    }

    /**
     * Returns the configured default server {@link Locale}.
     */
    public Locale defaultLocale() {
        return state.defaultLocale();
    }

    /**
     * Returns whether client locale detection is enabled.
     */
    public boolean useClientLocale() {
        return state.useClientLocale();
    }

    /**
     * Resolves the effective {@link Locale} for a {@link CommandSender}, honoring {@code use-client-locale}.
     */
    public Locale locale(final CommandSender viewer) {
        if (viewer instanceof Player player) {
            return resolveLocale(player.locale());
        }
        return state.defaultLocale();
    }

    /**
     * Resolves the effective {@link Locale} for a player's client locale when available.
     */
    public Locale resolveLocale(@Nullable final Locale clientLocale) {
        final State current = this.state;
        if (current.useClientLocale() && clientLocale != null) {
            return LanguageLoader.normalizeLocale(clientLocale);
        }
        return current.defaultLocale();
    }

    /**
     * Renders a single-line {@link MessageKey} for the given {@link Locale}.
     */
    public Component get(final Locale locale, final MessageKey key, final TagResolver... resolvers) {
        final State current = this.state;
        final CachedBundle cached = resolveCachedBundle(current, locale);
        if (resolvers.length == 0) {
            if (key == MessageKey.PREFIX) {
                return cached.prefixComponent();
            }
            return cached.staticCache().computeIfAbsent(key, k -> renderSingle(current, cached, k, resolvers));
        }
        return renderSingle(current, cached, key, resolvers);
    }

    /**
     * Returns the cached plain-text localized unknown-owner label for {@code viewer}.
     */
    public String unknownOwnerPlain(final CommandSender viewer) {
        return unknownOwnerPlain(locale(viewer));
    }

    /**
     * Returns the cached plain-text localized unknown-owner label for {@code locale}.
     */
    public String unknownOwnerPlain(final Locale locale) {
        return resolveCachedBundle(this.state, locale).unknownOwnerPlain();
    }

    /**
     * Returns the cached plain-text localized free-cost label for {@code viewer}.
     */
    public String freeCostPlain(final CommandSender viewer) {
        return freeCostPlain(locale(viewer));
    }

    /**
     * Returns the cached plain-text localized free-cost label for {@code locale}.
     */
    public String freeCostPlain(final Locale locale) {
        return resolveCachedBundle(this.state, locale).freeCostPlain();
    }

    /**
     * Renders a single-line cost amount placeholder ({@code <amount>}) using a pre-compiled template cache (#20).
     */
    public Component renderAmountPlaceholder(
            final Locale locale,
            final MessageKey key,
            final String amount
    ) {
        final State current = this.state;
        final CachedBundle cached = resolveCachedBundle(current, locale);
        CompiledTemplate template = cached.amountTemplates().get(key);
        if (template == null) {
            template = cached.amountTemplates().computeIfAbsent(
                    key,
                    k -> compileTemplate(current, cached, new TemplateCacheKey(k, ARG_AMOUNT))
            );
        }
        final CompiledNode root = template.root();
        if (root instanceof SlotNode slot) {
            return slot.style().isEmpty() ? Component.text(amount) : Component.text(amount, slot.style());
        }
        final Component amountComponent = Component.text(amount);
        if (root != null) {
            return root.render(new Component[]{amountComponent});
        }
        return renderSingle(current, cached, key, Placeholder.component("amount", amountComponent));
    }

    private static CompiledTemplate compileTemplate(
            final State current,
            final CachedBundle cached,
            final TemplateCacheKey cacheKey
    ) {
        final String raw = lookupString(current, cached.bundle(), cacheKey.key());
        if (raw.indexOf(SENTINEL_START) >= 0 || raw.indexOf(SENTINEL_END) >= 0) {
            return CompiledTemplate.UNSUPPORTED;
        }
        final String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("<gradient")
                || lower.contains("<rainbow")
                || lower.contains("<transition")
                || lower.contains("<hover")
                || lower.contains("<click")
                || lower.contains("<insert")
                || lower.contains("<selector")) {
            return CompiledTemplate.UNSUPPORTED;
        }

        final TagResolver.Builder builder = TagResolver.builder().resolver(cached.prefixResolver());
        final List<String> argNames = cacheKey.argNames();
        for (int i = 0; i < argNames.size(); i++) {
            builder.resolver(Placeholder.unparsed(argNames.get(i), SENTINEL_START + Integer.toString(i) + SENTINEL_END));
        }
        final Component parsed = MINI_MESSAGE.deserialize(raw, builder.build());
        final @Nullable CompiledNode compiled = compileNode(parsed, argNames.size());
        return compiled != null ? new CompiledTemplate(compiled) : CompiledTemplate.UNSUPPORTED;
    }

    private static @Nullable CompiledNode compileNode(final Component component, final int argCount) {
        if (!containsSentinel(component)) {
            return new StaticNode(component);
        }
        if (!(component instanceof TextComponent text)) {
            return null;
        }
        final Style style = text.style();
        if (style.hoverEvent() != null || style.clickEvent() != null || style.insertion() != null) {
            return null;
        }

        final String content = text.content();
        final List<CompiledNode> children = new ArrayList<>();
        if (content.indexOf(SENTINEL_START) >= 0) {
            int pos = 0;
            final int len = content.length();
            while (pos < len) {
                final int start = content.indexOf(SENTINEL_START, pos);
                if (start < 0) {
                    children.add(new StaticNode(Component.text(content.substring(pos))));
                    break;
                }
                if (start > pos) {
                    children.add(new StaticNode(Component.text(content.substring(pos, start))));
                }
                final int end = content.indexOf(SENTINEL_END, start + 1);
                if (end < 0) {
                    return null;
                }
                final int slotIndex;
                try {
                    slotIndex = Integer.parseInt(content.substring(start + 1, end));
                } catch (final NumberFormatException e) {
                    return null;
                }
                if (slotIndex < 0 || slotIndex >= argCount) {
                    return null;
                }
                if (start == 0 && end == len - 1 && text.children().isEmpty()) {
                    return new SlotNode(slotIndex, style);
                }
                children.add(new SlotNode(slotIndex, Style.empty()));
                pos = end + 1;
            }
        } else if (!content.isEmpty()) {
            children.add(new StaticNode(Component.text(content)));
        }

        for (final Component child : text.children()) {
            final @Nullable CompiledNode compiledChild = compileNode(child, argCount);
            if (compiledChild == null) {
                return null;
            }
            children.add(compiledChild);
        }
        return new GroupNode(Component.text("", style), List.copyOf(children));
    }

    private static boolean containsSentinel(final Component component) {
        if (component instanceof TextComponent text
                && (text.content().indexOf(SENTINEL_START) >= 0 || text.content().indexOf(SENTINEL_END) >= 0)) {
            return true;
        }
        for (final Component child : component.children()) {
            if (containsSentinel(child)) {
                return true;
            }
        }
        return false;
    }

    private static Component renderSingle(
            final State current,
            final CachedBundle cached,
            final MessageKey key,
            final TagResolver... resolvers
    ) {
        final String template = lookupString(current, cached.bundle(), key);
        if (key == MessageKey.PREFIX) {
            return MINI_MESSAGE.deserialize(template, resolvers);
        }
        final TagResolver combined = switch (resolvers.length) {
            case 0 -> cached.prefixResolver();
            case 1 -> TagResolver.resolver(cached.prefixResolver(), resolvers[0]);
            default -> TagResolver.builder()
                    .resolver(cached.prefixResolver())
                    .resolvers(resolvers)
                    .build();
        };
        return MINI_MESSAGE.deserialize(template, combined);
    }

    /**
     * Renders a single-line {@link MessageKey} for the given {@link CommandSender}.
     */
    public Component get(final CommandSender viewer, final MessageKey key, final TagResolver... resolvers) {
        return get(locale(viewer), key, resolvers);
    }

    /**
     * Renders a multi-line list {@link MessageKey} for the given {@link Locale}.
     */
    public List<Component> getList(final Locale locale, final MessageKey key, final TagResolver... resolvers) {
        final State current = this.state;
        final CachedBundle cached = resolveCachedBundle(current, locale);
        final List<String> templates = lookupList(current, cached.bundle(), key);
        final TagResolver combined = switch (resolvers.length) {
            case 0 -> cached.prefixResolver();
            case 1 -> TagResolver.resolver(cached.prefixResolver(), resolvers[0]);
            default -> TagResolver.builder()
                    .resolver(cached.prefixResolver())
                    .resolvers(resolvers)
                    .build();
        };
        final List<Component> result = new ArrayList<>(templates.size());
        for (final String line : templates) {
            result.add(MINI_MESSAGE.deserialize(line, combined));
        }
        return List.copyOf(result);
    }

    /**
     * Sends a localized message for {@code key} directly to {@code viewer}.
     */
    public void send(final CommandSender viewer, final MessageKey key, final TagResolver... resolvers) {
        viewer.sendMessage(get(viewer, key, resolvers));
    }

    /**
     * Resolves the best-matching pre-cached {@link CachedBundle} for {@code requested} without retaining
     * arbitrary unregistered client locales.
     */
    private static CachedBundle resolveCachedBundle(final State current, final Locale requested) {
        final CachedBundle direct = current.cachedBundles().get(requested);
        if (direct != null) {
            return direct;
        }
        if (requested.getCountry().isEmpty()) {
            final String directLang = requested.getLanguage();
            if (!directLang.isEmpty()) {
                final CachedBundle byDirectLang = current.cachedByLanguage().get(directLang);
                if (byDirectLang != null) {
                    return byDirectLang;
                }
            }
        }
        final Locale normalized = LanguageLoader.normalizeLocale(requested);
        // 1. Exact match (language + country)
        final CachedBundle exact = current.cachedBundles().get(normalized);
        if (exact != null) {
            return exact;
        }
        // 2. Language-only match (precomputed across registered bundles)
        final String language = normalized.getLanguage();
        if (!language.isEmpty()) {
            final CachedBundle byLang = current.cachedByLanguage().get(language);
            if (byLang != null) {
                return byLang;
            }
        }
        // 3 & 4. Configured default locale -> en_US -> empty fallback (precomputed)
        return current.defaultFallback();
    }

    /**
     * Finds a {@link CachedBundle} whose locale shares the given language code, selecting the lexicographically
     * smallest {@link Locale#toString()} for deterministic behavior across JVM restarts.
     */
    private static @Nullable CachedBundle findByLanguage(
            final Map<Locale, CachedBundle> bundles,
            final String language
    ) {
        if (language.isEmpty()) {
            return null;
        }
        final CachedBundle langOnly = bundles.get(Locale.of(language));
        if (langOnly != null) {
            return langOnly;
        }
        return bundles.entrySet().stream()
                .filter(entry -> entry.getKey().getLanguage().equals(language))
                .min(Map.Entry.comparingByKey(Comparator.comparing(Locale::toString)))
                .map(Map.Entry::getValue)
                .orElse(null);
    }

    /**
     * Looks up a single-line template string for {@code key}, falling back to the default locale and {@code en_US}.
     */
    private static String lookupString(
            final State current,
            final TranslationBundle bundle,
            final MessageKey key
    ) {
        return lookupString(current.bundles(), current.defaultLocale(), bundle, key);
    }

    private static String lookupString(
            final Map<Locale, TranslationBundle> bundles,
            final Locale defaultLocale,
            final TranslationBundle bundle,
            final MessageKey key
    ) {
        final String direct = bundle.strings().get(key);
        if (direct != null) {
            return direct;
        }
        final TranslationBundle def = bundles.get(defaultLocale);
        if (def != null) {
            final String defStr = def.strings().get(key);
            if (defStr != null) {
                return defStr;
            }
        }
        final TranslationBundle us = bundles.get(Locale.US);
        if (us != null) {
            final String usStr = us.strings().get(key);
            if (usStr != null) {
                return usStr;
            }
        }
        return key.path();
    }

    /**
     * Looks up a multi-line template list for {@code key}, falling back to the default locale and {@code en_US}.
     */
    private static List<String> lookupList(
            final State current,
            final TranslationBundle bundle,
            final MessageKey key
    ) {
        final List<String> direct = bundle.lists().get(key);
        if (direct != null) {
            return direct;
        }
        final TranslationBundle def = current.bundles().get(current.defaultLocale());
        if (def != null && def.lists().containsKey(key)) {
            return def.lists().get(key);
        }
        final TranslationBundle us = current.bundles().get(Locale.US);
        if (us != null && us.lists().containsKey(key)) {
            return us.lists().get(key);
        }
        return List.of(key.path());
    }

    // --- Convenience Formatting Methods ---

    /**
     * Returns the display name component for the Aetheryte creation item in the default server locale.
     */
    public Component aetheryteItemName() {
        return get(defaultLocale(), MessageKey.ITEM_NAME);
    }

    /**
     * Returns the lore lines for the Aetheryte creation item in the default server locale.
     */
    public List<Component> aetheryteItemLore() {
        return getList(defaultLocale(), MessageKey.ITEM_LORE);
    }

    /**
     * Formats the hologram text displayed above a placed Aetheryte for the given viewer.
     */
    public Component hologramTitle(final Player viewer, final String aetheryteName) {
        return hologramTitle(locale(viewer), aetheryteName);
    }

    /**
     * Formats the hologram text displayed above a placed Aetheryte for the given locale.
     */
    public Component hologramTitle(final Locale locale, final String aetheryteName) {
        return get(locale, MessageKey.HOLOGRAM_TITLE, Placeholder.unparsed("name", aetheryteName));
    }

    /**
     * Returns the free cost label for the given viewer.
     */
    public Component freeCostLabel(final CommandSender viewer) {
        return get(viewer, MessageKey.COST_FREE);
    }

    /**
     * Returns the localized label for free costs using a pre-resolved {@link Locale} (#20).
     */
    public Component freeCostLabel(final Locale locale) {
        return get(locale, MessageKey.COST_FREE);
    }

    /**
     * Returns the title for the Aetheryte creation dialog.
     */
    public Component createDialogTitle(final CommandSender viewer) {
        return get(viewer, MessageKey.DIALOG_CREATE_TITLE);
    }

    /**
     * Returns the description body for the Aetheryte creation dialog showing target coordinates.
     */
    public Component createDialogDescription(
            final CommandSender viewer,
            final String worldName,
            final int x,
            final int y,
            final int z
    ) {
        return createDialogDescription(viewer, Component.text(worldName), x, y, z);
    }

    public Component createDialogDescription(
            final CommandSender viewer,
            final Component worldDisplay,
            final int x,
            final int y,
            final int z
    ) {
        return get(
                viewer,
                MessageKey.DIALOG_CREATE_DESCRIPTION,
                Placeholder.component("world", worldDisplay),
                Placeholder.unparsed("x", Integer.toString(x)),
                Placeholder.unparsed("y", Integer.toString(y)),
                Placeholder.unparsed("z", Integer.toString(z))
        );
    }

    /**
     * Returns the label for the Aetheryte name input field.
     */
    public Component createDialogNameInputLabel(final CommandSender viewer) {
        return get(viewer, MessageKey.DIALOG_CREATE_NAME_INPUT_LABEL);
    }

    /**
     * Returns the initial default Aetheryte name string for the creation dialog input field.
     */
    public String createDialogDefaultName(final Player player) {
        final State current = this.state;
        final TranslationBundle bundle = resolveCachedBundle(current, locale(player)).bundle();
        final String template = lookupString(current, bundle, MessageKey.DIALOG_CREATE_DEFAULT_NAME);
        return template.replace("<player>", player.getName());
    }

    /**
     * Returns the label for the confirm placement button.
     */
    public Component buttonConfirmCreate(final CommandSender viewer) {
        return get(viewer, MessageKey.DIALOG_BUTTON_CONFIRM_CREATE);
    }

    /**
     * Returns the label for generic cancel buttons.
     */
    public Component buttonCancel(final CommandSender viewer) {
        return get(viewer, MessageKey.DIALOG_BUTTON_CANCEL);
    }

    /**
     * Returns the label for generic close buttons.
     */
    public Component buttonClose(final CommandSender viewer) {
        return get(viewer, MessageKey.DIALOG_BUTTON_CLOSE);
    }

    /**
     * Returns the title for the warp destination selection dialog.
     */
    public Component warpDialogTitle(final CommandSender viewer, final Aetheryte current) {
        return get(viewer, MessageKey.DIALOG_WARP_TITLE, Placeholder.unparsed("name", current.name()));
    }

    /**
     * Returns the common warp dialog header showing the current Aetheryte's name, owner, and coordinates (#53, #54).
     */
    public Component warpDialogHeader(final CommandSender viewer, final Aetheryte current, final String ownerName) {
        return warpDialogHeader(viewer, current, ownerName, Component.text(current.worldName()));
    }

    public Component warpDialogHeader(
            final CommandSender viewer,
            final Aetheryte current,
            final String ownerName,
            final Component worldDisplay
    ) {
        return get(
                viewer,
                MessageKey.DIALOG_WARP_HEADER,
                Placeholder.unparsed("name", current.name()),
                Placeholder.unparsed("owner", ownerName),
                Placeholder.component("world", worldDisplay),
                Placeholder.unparsed("x", Integer.toString(current.blockX())),
                Placeholder.unparsed("y", Integer.toString(current.blockY())),
                Placeholder.unparsed("z", Integer.toString(current.blockZ()))
        );
    }

    /**
     * Returns the body message for the warp destination selection dialog.
     */
    public Component warpDialogBody(final CommandSender viewer, final Aetheryte current, final int destinationCount) {
        return warpDialogBody(viewer, current, fallbackOwnerName(viewer, current), destinationCount);
    }

    /**
     * Returns the body message for the warp destination selection dialog with an explicit resolved owner name (#53).
     */
    public Component warpDialogBody(
            final CommandSender viewer,
            final Aetheryte current,
            final String ownerName,
            final int destinationCount
    ) {
        final MessageKey key = destinationCount == 0 ? MessageKey.DIALOG_WARP_BODY_EMPTY : MessageKey.DIALOG_WARP_BODY_SELECT;
        return get(
                viewer,
                key,
                Placeholder.unparsed("name", current.name()),
                Placeholder.unparsed("owner", ownerName)
        );
    }

    /**
     * Returns the button label for an available warp destination entry showing its name and cost (#13).
     */
    public Component warpDestinationLabel(
            final CommandSender viewer,
            final Aetheryte destination,
            final Component costDisplay
    ) {
        return warpDestinationLabel(locale(viewer), destination, costDisplay);
    }

    /**
     * Returns the button label for an available warp destination entry using a pre-resolved {@link Locale} (#13, #20).
     */
    public Component warpDestinationLabel(
            final Locale locale,
            final Aetheryte destination,
            final Component costDisplay
    ) {
        return renderWarpDestinationLabel(locale, MessageKey.DIALOG_WARP_DESTINATION_AVAILABLE, destination, destination.ownerName(), costDisplay, false);
    }

    /**
     * Returns the button label for an available warp destination entry showing its name, owner, and cost (#13, #53).
     */
    public Component warpDestinationLabel(
            final CommandSender viewer,
            final Aetheryte destination,
            final String ownerName,
            final Component costDisplay
    ) {
        return warpDestinationLabel(locale(viewer), destination, ownerName, costDisplay, false);
    }

    /**
     * Returns the button label for an available warp destination entry with optional favorite badge (#13, #53, #56).
     */
    public Component warpDestinationLabel(
            final CommandSender viewer,
            final Aetheryte destination,
            final String ownerName,
            final Component costDisplay,
            final boolean favorite
    ) {
        return warpDestinationLabel(locale(viewer), destination, ownerName, costDisplay, favorite);
    }

    /**
     * Returns the button label for an available warp destination entry using a pre-resolved {@link Locale} (#13, #20, #53, #56).
     */
    public Component warpDestinationLabel(
            final Locale locale,
            final Aetheryte destination,
            final String ownerName,
            final Component costDisplay,
            final boolean favorite
    ) {
        return renderWarpDestinationLabel(locale, MessageKey.DIALOG_WARP_DESTINATION_AVAILABLE, destination, ownerName, costDisplay, favorite);
    }

    /**
     * Returns the button label for an unavailable warp destination entry (#13).
     */
    public Component warpDestinationUnavailableLabel(
            final CommandSender viewer,
            final Aetheryte destination,
            final Component costDisplay
    ) {
        return warpDestinationUnavailableLabel(locale(viewer), destination, costDisplay);
    }

    /**
     * Returns the button label for an unavailable warp destination entry using a pre-resolved {@link Locale} (#13, #20).
     */
    public Component warpDestinationUnavailableLabel(
            final Locale locale,
            final Aetheryte destination,
            final Component costDisplay
    ) {
        return renderWarpDestinationLabel(locale, MessageKey.DIALOG_WARP_DESTINATION_UNAVAILABLE, destination, destination.ownerName(), costDisplay, false);
    }

    /**
     * Returns the button label for an unavailable warp destination entry with an explicit owner name (#13, #53).
     */
    public Component warpDestinationUnavailableLabel(
            final CommandSender viewer,
            final Aetheryte destination,
            final String ownerName,
            final Component costDisplay
    ) {
        return warpDestinationUnavailableLabel(locale(viewer), destination, ownerName, costDisplay, false);
    }

    /**
     * Returns the button label for an unavailable warp destination entry with optional favorite badge (#13, #53, #56).
     */
    public Component warpDestinationUnavailableLabel(
            final CommandSender viewer,
            final Aetheryte destination,
            final String ownerName,
            final Component costDisplay,
            final boolean favorite
    ) {
        return warpDestinationUnavailableLabel(locale(viewer), destination, ownerName, costDisplay, favorite);
    }

    /**
     * Returns the button label for an unavailable warp destination entry using a pre-resolved {@link Locale} (#13, #20, #53, #56).
     */
    public Component warpDestinationUnavailableLabel(
            final Locale locale,
            final Aetheryte destination,
            final String ownerName,
            final Component costDisplay,
            final boolean favorite
    ) {
        return renderWarpDestinationLabel(locale, MessageKey.DIALOG_WARP_DESTINATION_UNAVAILABLE, destination, ownerName, costDisplay, favorite);
    }

    private Component renderWarpDestinationLabel(
            final Locale locale,
            final MessageKey key,
            final Aetheryte destination,
            final @Nullable String ownerName,
            final Component costDisplay,
            final boolean favorite
    ) {
        final State current = this.state;
        final CachedBundle cached = resolveCachedBundle(current, locale);
        final String effectiveOwner = ownerName != null ? ownerName : cached.unknownOwnerPlain();
        CompiledTemplate template = cached.destinationLabelTemplates().get(key);
        if (template == null) {
            template = cached.destinationLabelTemplates().computeIfAbsent(
                    key,
                    k -> compileTemplate(current, cached, new TemplateCacheKey(k, ARG_NAME_OWNER_COST))
            );
        }
        final Component base;
        final CompiledNode root = template.root();
        if (root instanceof GroupNode groupNode) {
            base = groupNode.renderDestination(destination.name(), effectiveOwner, costDisplay);
        } else if (root instanceof SlotNode slotNode) {
            base = slotNode.renderDestination(destination.name(), effectiveOwner, costDisplay);
        } else if (root != null) {
            base = root.render(new Component[]{Component.text(destination.name()), Component.text(effectiveOwner), costDisplay});
        } else {
            base = renderSingle(
                    current,
                    cached,
                    key,
                    Placeholder.component("name", Component.text(destination.name())),
                    Placeholder.component("owner", Component.text(effectiveOwner)),
                    Placeholder.component("cost", costDisplay)
            );
        }
        return favorite ? get(locale, MessageKey.DIALOG_WARP_FAVORITE_BADGE).append(base) : base;
    }

    /**
     * Returns the button tooltip for a warp destination entry showing world, coordinates, distance, cost, and status (#13).
     */
    public Component warpDestinationTooltip(
            final CommandSender viewer,
            final Aetheryte current,
            final Aetheryte destination,
            final Component costDisplay,
            final boolean allowed,
            final @Nullable Component denyReason
    ) {
        return warpDestinationTooltip(
                viewer,
                current,
                destination,
                fallbackOwnerName(viewer, destination),
                costDisplay,
                allowed,
                denyReason
        );
    }

    /**
     * Returns the button tooltip for a warp destination entry showing owner, world, coordinates, distance, cost, and status (#13, #53).
     */
    public Component warpDestinationTooltip(
            final CommandSender viewer,
            final Aetheryte current,
            final Aetheryte destination,
            final String ownerName,
            final Component costDisplay,
            final boolean allowed,
            final @Nullable Component denyReason
    ) {
        return warpDestinationTooltip(
                viewer,
                current,
                destination,
                Component.text(destination.worldName()),
                ownerName,
                costDisplay,
                allowed,
                denyReason
        );
    }

    public Component warpDestinationTooltip(
            final CommandSender viewer,
            final Aetheryte current,
            final Aetheryte destination,
            final Component destinationWorldDisplay,
            final String ownerName,
            final Component costDisplay,
            final boolean allowed,
            final @Nullable Component denyReason
    ) {
        final Locale loc = locale(viewer);
        final OptionalDouble distance = current.distanceTo(destination);
        final Component distanceText = distance.isPresent()
                ? get(
                        loc,
                        MessageKey.DIALOG_WARP_DISTANCE_BLOCKS,
                        Placeholder.unparsed("blocks", Long.toString(Math.round(distance.getAsDouble())))
                )
                : get(loc, MessageKey.DIALOG_WARP_DISTANCE_OTHER_DIMENSION);

        final TagResolver.Builder resolvers = TagResolver.builder()
                .resolver(Placeholder.unparsed("owner", ownerName))
                .resolver(Placeholder.component("world", destinationWorldDisplay))
                .resolver(Placeholder.unparsed("x", Integer.toString(destination.blockX())))
                .resolver(Placeholder.unparsed("y", Integer.toString(destination.blockY())))
                .resolver(Placeholder.unparsed("z", Integer.toString(destination.blockZ())))
                .resolver(Placeholder.component("distance", distanceText))
                .resolver(Placeholder.component("cost", costDisplay));

        if (allowed) {
            return get(loc, MessageKey.DIALOG_WARP_TOOLTIP_ALLOWED, resolvers.build());
        }

        final Component effectiveReason = denyReason != null
                ? denyReason
                : get(loc, MessageKey.ERROR_WARP_REQUIREMENTS_NOT_MET);
        resolvers.resolver(Placeholder.component("reason", effectiveReason));
        return get(loc, MessageKey.DIALOG_WARP_TOOLTIP_DENIED, resolvers.build());
    }

    private String fallbackOwnerName(final CommandSender viewer, final Aetheryte aetheryte) {
        return fallbackOwnerName(locale(viewer), aetheryte);
    }

    private String fallbackOwnerName(final Locale locale, final Aetheryte aetheryte) {
        if (aetheryte.ownerName() != null) {
            return aetheryte.ownerName();
        }
        return unknownOwnerPlain(locale);
    }

    /**
     * Returns the root menu body prompt message (#54).
     */
    public Component warpRootBody(final CommandSender viewer, final Aetheryte current, final String ownerName) {
        return warpRootBody(viewer, current, ownerName, Component.text(current.worldName()));
    }

    public Component warpRootBody(
            final CommandSender viewer,
            final Aetheryte current,
            final String ownerName,
            final Component worldDisplay
    ) {
        return get(
                viewer,
                MessageKey.DIALOG_WARP_ROOT_BODY,
                Placeholder.unparsed("name", current.name()),
                Placeholder.unparsed("owner", ownerName),
                Placeholder.component("world", worldDisplay),
                Placeholder.unparsed("x", Integer.toString(current.blockX())),
                Placeholder.unparsed("y", Integer.toString(current.blockY())),
                Placeholder.unparsed("z", Integer.toString(current.blockZ()))
        );
    }

    /**
     * Returns a formatted world category button label according to {@link World.Environment} (#54).
     */
    public Component warpWorldCategoryLabel(
            final CommandSender viewer,
            final World.Environment environment,
            final String worldName,
            final int count,
            final boolean currentWorld
    ) {
        return warpWorldCategoryLabel(viewer, environment, Component.text(worldName), count, currentWorld);
    }

    public Component warpWorldCategoryLabel(
            final CommandSender viewer,
            final World.Environment environment,
            final Component worldDisplay,
            final int count,
            final boolean currentWorld
    ) {
        final MessageKey key = switch (environment) {
            case NORMAL -> MessageKey.DIALOG_WARP_CATEGORY_WORLD_OVERWORLD;
            case NETHER -> MessageKey.DIALOG_WARP_CATEGORY_WORLD_NETHER;
            case THE_END -> MessageKey.DIALOG_WARP_CATEGORY_WORLD_END;
            case CUSTOM -> MessageKey.DIALOG_WARP_CATEGORY_WORLD_CUSTOM;
        };
        final Component currentBadge = currentWorld
                ? get(viewer, MessageKey.DIALOG_WARP_CATEGORY_WORLD_CURRENT_BADGE)
                : Component.empty();
        return get(
                viewer,
                key,
                Placeholder.component("world", worldDisplay),
                Placeholder.unparsed("count", Integer.toString(count)),
                Placeholder.component("current", currentBadge)
        );
    }

    /**
     * Returns a formatted Hub-hosted network category button label (#87).
     */
    public Component warpNetworkCategoryLabel(
            final CommandSender viewer,
            final String networkName,
            final int count
    ) {
        return get(
                viewer,
                MessageKey.DIALOG_WARP_CATEGORY_NETWORK,
                Placeholder.unparsed("network", networkName),
                Placeholder.unparsed("count", Integer.toString(count))
        );
    }

    /**
     * Returns a formatted Hub-hosted network category tooltip (#87).
     */
    public Component warpNetworkCategoryTooltip(
            final CommandSender viewer,
            final String networkName,
            final int count
    ) {
        return get(
                viewer,
                MessageKey.DIALOG_WARP_CATEGORY_NETWORK_TOOLTIP,
                Placeholder.unparsed("network", networkName),
                Placeholder.unparsed("count", Integer.toString(count))
        );
    }

    /**
     * Returns the list header scope label for a Hub-hosted network destination view (#87).
     */
    public Component warpNetworkScopeLabel(final CommandSender viewer, final String networkName) {
        return get(
                viewer,
                MessageKey.DIALOG_WARP_SCOPE_NETWORK,
                Placeholder.unparsed("network", networkName)
        );
    }

    /**
     * Returns the localized label for the given {@link WarpSortOrder} (#55).
     */
    public Component warpSortOrderLabel(final CommandSender viewer, final WarpSortOrder order) {
        final MessageKey key = switch (order) {
            case DISTANCE -> MessageKey.DIALOG_WARP_SORT_DISTANCE;
            case NAME -> MessageKey.DIALOG_WARP_SORT_NAME;
            case OWNER -> MessageKey.DIALOG_WARP_SORT_OWNER;
            case CREATED -> MessageKey.DIALOG_WARP_SORT_CREATED;
        };
        return get(viewer, key);
    }

    /**
     * Returns the header body for a paginated, filterable warp list screen (#54, #55).
     */
    public Component warpListHeader(
            final CommandSender viewer,
            final Component scopeLabel,
            final WarpSortOrder sortOrder,
            final String searchQuery,
            final int currentPageZeroBased,
            final int totalPages,
            final int totalItems
    ) {
        Component header = get(
                viewer,
                MessageKey.DIALOG_WARP_LIST_HEADER,
                Placeholder.component("scope", scopeLabel),
                Placeholder.component("sort", warpSortOrderLabel(viewer, sortOrder))
        );
        if (!searchQuery.isEmpty()) {
            header = header.append(get(
                    viewer,
                    MessageKey.DIALOG_WARP_LIST_HEADER_SEARCH,
                    Placeholder.unparsed("query", searchQuery)
            ));
        }
        if (totalItems > 0) {
            header = header.append(Component.newline()).append(get(
                    viewer,
                    MessageKey.DIALOG_WARP_PAGE_INDICATOR,
                    Placeholder.unparsed("current", Integer.toString(currentPageZeroBased + 1)),
                    Placeholder.unparsed("total", Integer.toString(totalPages)),
                    Placeholder.unparsed("count", Integer.toString(totalItems))
            ));
        }
        return header;
    }

    /**
     * Returns the operations dialog title (#57).
     */
    public Component operationsDialogTitle(final CommandSender viewer, final Aetheryte current) {
        return get(viewer, MessageKey.DIALOG_OPERATIONS_TITLE, Placeholder.unparsed("name", current.name()));
    }

    /**
     * Returns the operations dialog body showing Aetheryte details (#57).
     */
    public Component operationsDialogBody(
            final CommandSender viewer,
            final Aetheryte current,
            final String ownerName,
            final String variationDisplayNameMiniMessage
    ) {
        return operationsDialogBody(
                viewer,
                current,
                ownerName,
                Component.text(current.worldName()),
                variationDisplayNameMiniMessage
        );
    }

    public Component operationsDialogBody(
            final CommandSender viewer,
            final Aetheryte current,
            final String ownerName,
            final Component worldDisplay,
            final String variationDisplayNameMiniMessage
    ) {
        return operationsDialogBody(
                viewer,
                current,
                ownerName,
                worldDisplay,
                variationDisplayNameMiniMessage,
                null
        );
    }

    public Component operationsDialogBody(
            final CommandSender viewer,
            final Aetheryte current,
            final String ownerName,
            final Component worldDisplay,
            final String variationDisplayNameMiniMessage,
            final @Nullable String networkName
    ) {
        final Component networkDisplay = (networkName != null && !networkName.isBlank())
                ? Component.text(networkName)
                : get(viewer, MessageKey.NETWORK_NONE);
        return get(
                viewer,
                MessageKey.DIALOG_OPERATIONS_BODY,
                Placeholder.unparsed("name", current.name()),
                Placeholder.unparsed("owner", ownerName),
                Placeholder.component("world", worldDisplay),
                Placeholder.unparsed("x", Integer.toString(current.blockX())),
                Placeholder.unparsed("y", Integer.toString(current.blockY())),
                Placeholder.unparsed("z", Integer.toString(current.blockZ())),
                Placeholder.component("variation", MINI_MESSAGE.deserialize(variationDisplayNameMiniMessage)),
                Placeholder.component("visibility", visibilityLabel(viewer, current.visibility())),
                Placeholder.component("network", networkDisplay),
                Placeholder.unparsed("invited", Integer.toString(current.invitedPlayers().size()))
        );
    }

    /**
     * Returns the label for the button that opens the Aetheryte removal confirmation dialog.
     */
    public Component buttonOpenRemoveConfirm(final CommandSender viewer) {
        return get(viewer, MessageKey.DIALOG_BUTTON_OPEN_REMOVE_CONFIRM);
    }

    /**
     * Returns the tooltip for the button that opens the Aetheryte removal confirmation dialog.
     */
    public Component buttonOpenRemoveConfirmTooltip(final CommandSender viewer) {
        return get(viewer, MessageKey.DIALOG_BUTTON_OPEN_REMOVE_CONFIRM_TOOLTIP);
    }

    /**
     * Returns the title for the Aetheryte removal confirmation dialog.
     */
    public Component removeConfirmDialogTitle(final CommandSender viewer, final Aetheryte aetheryte) {
        return get(viewer, MessageKey.DIALOG_REMOVE_TITLE, Placeholder.unparsed("name", aetheryte.name()));
    }

    /**
     * Returns the body message for the Aetheryte removal confirmation dialog.
     */
    public Component removeConfirmDialogBody(final CommandSender viewer, final Aetheryte aetheryte) {
        return get(viewer, MessageKey.DIALOG_REMOVE_BODY, Placeholder.unparsed("name", aetheryte.name()));
    }

    /**
     * Returns the label for the final confirm removal button.
     */
    public Component buttonConfirmRemove(final CommandSender viewer) {
        return get(viewer, MessageKey.DIALOG_BUTTON_CONFIRM_REMOVE);
    }

    /**
     * Returns the notification message sent when an Aetheryte is placed.
     */
    public Component aetheryteCreated(final CommandSender viewer, final Aetheryte aetheryte) {
        return get(viewer, MessageKey.AETHERYTE_CREATED, Placeholder.unparsed("name", aetheryte.name()));
    }

    /**
     * Returns the notification message sent when an Aetheryte is removed.
     */
    public Component aetheryteRemoved(final CommandSender viewer, final String name) {
        return get(viewer, MessageKey.AETHERYTE_REMOVED, Placeholder.unparsed("name", name));
    }

    /**
     * Returns the notification message sent when a player warps to an Aetheryte.
     */
    public Component warpedTo(final CommandSender viewer, final Aetheryte destination) {
        return get(viewer, MessageKey.WARP_SUCCESS, Placeholder.unparsed("name", destination.name()));
    }

    /**
     * Returns the error message when a player cannot warp due to a specific reason.
     */
    public Component errorWarpDenied(final CommandSender viewer, final Component reason) {
        return get(viewer, MessageKey.ERROR_WARP_DENIED, Placeholder.component("reason", reason));
    }

    /**
     * Returns the variation line for the Aetheryte creation dialog (#37).
     */
    public Component createDialogVariation(final CommandSender viewer, final String variationDisplayNameMiniMessage) {
        final Component variationComponent = MINI_MESSAGE.deserialize(variationDisplayNameMiniMessage);
        return get(viewer, MessageKey.DIALOG_CREATE_VARIATION, Placeholder.component("variation", variationComponent));
    }

    /**
     * Returns the error message when the surrounding clearance volume is obstructed (#42).
     */
    public Component errorClearanceInsufficient(final CommandSender viewer, final int horizontalSpan, final int height) {
        return get(
                viewer,
                MessageKey.ERROR_CLEARANCE_INSUFFICIENT,
                Placeholder.unparsed("width", Integer.toString(horizontalSpan)),
                Placeholder.unparsed("height", Integer.toString(height))
        );
    }

    /**
     * Returns the error message when the global per-player Aetheryte limit is reached (#43).
     */
    public Component errorLimitReachedGlobal(final CommandSender viewer, final int max) {
        return get(viewer, MessageKey.ERROR_LIMIT_REACHED_GLOBAL, Placeholder.unparsed("max", Integer.toString(max)));
    }

    /**
     * Returns the error message when the per-variation placement limit is reached (#43).
     */
    public Component errorLimitReachedVariation(
            final CommandSender viewer,
            final String variationDisplayNameMiniMessage,
            final int max
    ) {
        final Component variationComponent = MINI_MESSAGE.deserialize(variationDisplayNameMiniMessage);
        return get(
                viewer,
                MessageKey.ERROR_LIMIT_REACHED_VARIATION,
                Placeholder.component("variation", variationComponent),
                Placeholder.unparsed("max", Integer.toString(max))
        );
    }

    /**
     * Returns the error message when the player is on placement cooldown (#43).
     */
    public Component errorPlacementCooldown(final CommandSender viewer, final int remainingTicks) {
        return get(viewer, MessageKey.ERROR_PLACEMENT_COOLDOWN, Placeholder.unparsed("seconds", formatTicksAsSeconds(remainingTicks)));
    }

    private static String formatTicksAsSeconds(final int ticks) {
        final double secondsValue = Math.max(0.1, ticks / 20.0);
        return String.format(Locale.ROOT, "%.1f", secondsValue);
    }

    /**
     * Returns the error message when an unknown variation identifier is given to a command (#37).
     */
    public Component commandUnknownVariation(final CommandSender viewer, final String variationId) {
        return get(viewer, MessageKey.COMMAND_UNKNOWN_VARIATION, Placeholder.unparsed("variation", variationId));
    }

    /**
     * Returns the confirmation message when giving Aetheryte items via command.
     */
    public Component commandGivenItem(final CommandSender viewer, final String playerName, final int amount) {
        return get(
                viewer,
                MessageKey.COMMAND_GIVEN_ITEM,
                Placeholder.unparsed("player", playerName),
                Placeholder.unparsed("amount", Integer.toString(amount))
        );
    }

    public Component errorDimensionPlaceDisabled(final CommandSender viewer, final Component worldDisplay) {
        return get(
                viewer,
                MessageKey.ERROR_DIMENSION_PLACE_DISABLED,
                Placeholder.component("world", worldDisplay)
        );
    }

    public Component errorDimensionUseDisabled(final CommandSender viewer, final Component worldDisplay) {
        return errorDimensionUseDisabled(locale(viewer), worldDisplay);
    }

    public Component errorDimensionUseDisabled(final Locale locale, final Component worldDisplay) {
        return get(
                locale,
                MessageKey.ERROR_DIMENSION_USE_DISABLED,
                Placeholder.component("world", worldDisplay)
        );
    }

    public Component errorTooManyPets(final CommandSender viewer, final int max) {
        return errorTooManyPets(locale(viewer), max);
    }

    public Component errorTooManyPets(final Locale locale, final int max) {
        return get(
                locale,
                MessageKey.ERROR_TOO_MANY_PETS,
                Placeholder.unparsed("max", String.valueOf(max))
        );
    }

    /**
     * Joins localized bypass reasons into a single inline component (#69).
     */
    public Component joinBypassReasons(final CommandSender viewer, final List<Component> reasons) {
        if (reasons.isEmpty()) {
            return Component.empty();
        }
        return Component.join(JoinConfiguration.separator(get(viewer, MessageKey.BYPASS_SEPARATOR)), reasons);
    }

    /**
     * Formats the chat notification sent when one or more restrictions were bypassed (#69).
     */
    public Component bypassNotice(final CommandSender viewer, final List<Component> reasons) {
        return get(
                viewer,
                MessageKey.AETHERYTE_BYPASSED_NOTICE,
                Placeholder.component("reasons", joinBypassReasons(viewer, reasons))
        );
    }

    /**
     * Formats the dialog notice line shown when placement restrictions are bypassed (#69).
     */
    public Component createDialogBypassNotice(final CommandSender viewer, final List<Component> reasons) {
        return get(
                viewer,
                MessageKey.DIALOG_CREATE_BYPASS_NOTICE,
                Placeholder.component("reasons", joinBypassReasons(viewer, reasons))
        );
    }

    /**
     * Formats the bypass reason for dimension placement restrictions (#69).
     */
    public Component bypassReasonDimensionPlace(final CommandSender viewer, final Component worldDisplay) {
        return get(viewer, MessageKey.BYPASS_REASON_DIMENSION_PLACE, Placeholder.component("world", worldDisplay));
    }

    /**
     * Formats the bypass reason for dimension usage restrictions (#69).
     */
    public Component bypassReasonDimensionUse(final CommandSender viewer, final Component worldDisplay) {
        return get(viewer, MessageKey.BYPASS_REASON_DIMENSION_USE, Placeholder.component("world", worldDisplay));
    }

    /**
     * Formats the bypass reason for global placement limit (#69).
     */
    public Component bypassReasonLimitGlobal(final CommandSender viewer, final int max) {
        return get(viewer, MessageKey.BYPASS_REASON_LIMIT_GLOBAL, Placeholder.unparsed("max", Integer.toString(max)));
    }

    /**
     * Formats the bypass reason for variation placement limit (#69).
     */
    public Component bypassReasonLimitVariation(
            final CommandSender viewer,
            final String variationDisplayNameMiniMessage,
            final int max
    ) {
        final Component variationComponent = MINI_MESSAGE.deserialize(variationDisplayNameMiniMessage);
        return get(
                viewer,
                MessageKey.BYPASS_REASON_LIMIT_VARIATION,
                Placeholder.component("variation", variationComponent),
                Placeholder.unparsed("max", Integer.toString(max))
        );
    }

    /**
     * Formats the bypass reason for placement cooldown (#69).
     */
    public Component bypassReasonPlacementCooldown(final CommandSender viewer, final int remainingTicks) {
        return get(
                viewer,
                MessageKey.BYPASS_REASON_PLACEMENT_COOLDOWN,
                Placeholder.unparsed("seconds", formatTicksAsSeconds(remainingTicks))
        );
    }

    /**
     * Formats the bypass reason for minimum placement distance (#69).
     */
    public Component bypassReasonPlacementDistance(final CommandSender viewer, final double distance) {
        return get(
                viewer,
                MessageKey.BYPASS_REASON_PLACEMENT_DISTANCE,
                Placeholder.unparsed("distance", String.format(Locale.ROOT, "%.1f", distance))
        );
    }

    /**
     * Formats the bypass reason for placement cost (#69).
     */
    public Component bypassReasonCostPlace(final CommandSender viewer, final Component costDisplay) {
        return get(viewer, MessageKey.BYPASS_REASON_COST_PLACE, Placeholder.component("cost", costDisplay));
    }

    /**
     * Formats the bypass reason for warp cost (#69).
     */
    public Component bypassReasonCostWarp(final CommandSender viewer, final Component costDisplay) {
        return get(viewer, MessageKey.BYPASS_REASON_COST_WARP, Placeholder.component("cost", costDisplay));
    }

    /**
     * Formats the warp root dialog notice shown when warp costs are bypassed (#69).
     */
    public Component warpBodyCostBypassed(final CommandSender viewer, final Component reason) {
        return get(viewer, MessageKey.DIALOG_WARP_BODY_COST_BYPASSED, Placeholder.component("reason", reason));
    }

    /**
     * Formats the tooltip line shown on warp buttons when restrictions are bypassed (#69).
     */
    public Component warpTooltipBypassed(final CommandSender viewer, final List<Component> reasons) {
        return get(
                viewer,
                MessageKey.DIALOG_WARP_TOOLTIP_BYPASSED,
                Placeholder.component("reasons", joinBypassReasons(viewer, reasons))
        );
    }

    /**
     * Formats the localized visibility badge component (#24).
     */
    public Component visibilityLabel(final CommandSender viewer, final AetheryteVisibility visibility) {
        return switch (visibility) {
            case PUBLIC -> get(viewer, MessageKey.VISIBILITY_PUBLIC);
            case INVITE_ONLY -> get(viewer, MessageKey.VISIBILITY_INVITE_ONLY);
            case OWNER_ONLY -> get(viewer, MessageKey.VISIBILITY_OWNER_ONLY);
        };
    }

    /**
     * Formats the bypass reason for visibility restrictions (#24).
     */
    public Component bypassReasonVisibility(final CommandSender viewer, final AetheryteVisibility visibility) {
        return get(
                viewer,
                MessageKey.BYPASS_REASON_VISIBILITY,
                Placeholder.component("visibility", visibilityLabel(viewer, visibility))
        );
    }

    /**
     * Returns the notification sent when Aetheryte or network visibility is changed (#24, #27).
     */
    public Component aetheryteVisibilityChanged(final CommandSender viewer, final Aetheryte updated) {
        return aetheryteVisibilityChanged(viewer, updated.name(), updated.visibility());
    }

    /**
     * Returns the notification sent when Aetheryte or network visibility is changed (#24, #27).
     */
    public Component aetheryteVisibilityChanged(
            final CommandSender viewer,
            final String targetName,
            final AetheryteVisibility visibility
    ) {
        return get(
                viewer,
                MessageKey.AETHERYTE_VISIBILITY_CHANGED,
                Placeholder.unparsed("name", targetName),
                Placeholder.component("visibility", visibilityLabel(viewer, visibility))
        );
    }

    /**
     * Returns the notification sent when visibility placement cost is charged for a visibility change (#25).
     */
    public Component aetheryteVisibilityCostCharged(final CommandSender viewer, final Component costDisplay) {
        return get(viewer, MessageKey.AETHERYTE_VISIBILITY_COST_CHARGED, Placeholder.component("cost", costDisplay));
    }

    /**
     * Returns the notification sent when a network is renamed (#27).
     */
    public Component aetheryteNetworkRenamed(final CommandSender viewer, final AetheryteNetwork updated) {
        return get(
                viewer,
                MessageKey.AETHERYTE_NETWORK_RENAMED,
                Placeholder.unparsed("name", updated.name())
        );
    }

    /**
     * Returns the notification sent when a player is invited to an Aetheryte or network (#24, #27).
     */
    public Component aetheryteInviteeAdded(final CommandSender viewer, final Aetheryte updated, final String playerName) {
        return aetheryteInviteeAdded(viewer, updated.name(), playerName);
    }

    /**
     * Returns the notification sent when a player is invited to an Aetheryte or network (#24, #27).
     */
    public Component aetheryteInviteeAdded(final CommandSender viewer, final String targetName, final String playerName) {
        return get(
                viewer,
                MessageKey.AETHERYTE_INVITEE_ADDED,
                Placeholder.unparsed("name", targetName),
                Placeholder.unparsed("player", playerName)
        );
    }

    /**
     * Returns the notification sent when a player is removed from an invite list (#24, #27).
     */
    public Component aetheryteInviteeRemoved(final CommandSender viewer, final Aetheryte updated, final String playerName) {
        return aetheryteInviteeRemoved(viewer, updated.name(), playerName);
    }

    /**
     * Returns the notification sent when a player is removed from an invite list (#24, #27).
     */
    public Component aetheryteInviteeRemoved(final CommandSender viewer, final String targetName, final String playerName) {
        return get(
                viewer,
                MessageKey.AETHERYTE_INVITEE_REMOVED,
                Placeholder.unparsed("name", targetName),
                Placeholder.unparsed("player", playerName)
        );
    }

    /**
     * Returns the error message when the global per-player network limit is reached (#27).
     */
    public Component errorNetworkLimitGlobal(final CommandSender viewer, final int max) {
        return get(viewer, MessageKey.ERROR_NETWORK_LIMIT_GLOBAL, Placeholder.unparsed("max", Integer.toString(max)));
    }

    /**
     * Returns the error message when the variation per-player network limit is reached (#27).
     */
    public Component errorNetworkLimitVariation(
            final CommandSender viewer,
            final String variationDisplayNameMiniMessage,
            final int max
    ) {
        return get(
                viewer,
                MessageKey.ERROR_NETWORK_LIMIT_VARIATION,
                Placeholder.component("variation", MINI_MESSAGE.deserialize(variationDisplayNameMiniMessage)),
                Placeholder.unparsed("max", Integer.toString(max))
        );
    }

    /**
     * Returns the error message when a network's maximum Aetheryte count is reached (#27).
     */
    public Component errorNetworkAetheryteLimit(final CommandSender viewer, final int max) {
        return get(viewer, MessageKey.ERROR_NETWORK_AETHERYTE_LIMIT, Placeholder.unparsed("max", Integer.toString(max)));
    }

    /**
     * Returns the error message when a new network Aetheryte exceeds {@code network.limit.max-distance} (#27).
     */
    public Component errorNetworkTooFar(final CommandSender viewer, final double maxDistance) {
        return get(
                viewer,
                MessageKey.ERROR_NETWORK_TOO_FAR,
                Placeholder.unparsed("distance", String.format(Locale.ROOT, "%.1f", maxDistance))
        );
    }

    /**
     * Returns the notification sent when a Hub-hosted network is created (#27).
     */
    public Component aetheryteNetworkCreated(
            final CommandSender viewer,
            final AetheryteNetwork network,
            final String hubName
    ) {
        return get(
                viewer,
                MessageKey.AETHERYTE_NETWORK_CREATED,
                Placeholder.unparsed("name", network.name()),
                Placeholder.unparsed("hub", hubName)
        );
    }

    /**
     * Returns the notification sent when a Hub-hosted network is deleted (#27).
     */
    public Component aetheryteNetworkDeleted(final CommandSender viewer, final AetheryteNetwork network) {
        return get(viewer, MessageKey.AETHERYTE_NETWORK_DELETED, Placeholder.unparsed("name", network.name()));
    }

    /**
     * Returns the notification sent when an admin cascade-removes a Hub together with its networks and children (#27).
     */
    public Component aetheryteHubCascadeRemoved(
            final CommandSender viewer,
            final String hubName,
            final int networks,
            final int children
    ) {
        return get(
                viewer,
                MessageKey.AETHERYTE_HUB_CASCADE_REMOVED,
                Placeholder.unparsed("name", hubName),
                Placeholder.unparsed("networks", Integer.toString(networks)),
                Placeholder.unparsed("children", Integer.toString(children))
        );
    }

    /**
     * Returns the warning appended to the Hub removal dialog for admins when cascade removal applies (#27).
     */
    public Component removeHubCascadeWarning(final CommandSender viewer, final int networks, final int children) {
        return get(
                viewer,
                MessageKey.DIALOG_REMOVE_HUB_CASCADE_WARNING,
                Placeholder.unparsed("networks", Integer.toString(networks)),
                Placeholder.unparsed("children", Integer.toString(children))
        );
    }

    /**
     * Returns the warning appended to the network deletion dialog for admins when connected children exist (#27).
     */
    public Component deleteNetworkCascadeWarning(final CommandSender viewer, final int members) {
        return get(
                viewer,
                MessageKey.DIALOG_DELETE_NETWORK_CASCADE_WARNING,
                Placeholder.unparsed("members", Integer.toString(members))
        );
    }

    /**
     * Returns the error sent when a non-admin tries to remove a Hub that still has child Aetherytes (#27).
     */
    public Component errorHubHasChildNetworks(
            final CommandSender viewer,
            final String hubName,
            final int networks,
            final int children
    ) {
        return get(
                viewer,
                MessageKey.ERROR_HUB_HAS_CHILD_NETWORKS,
                Placeholder.unparsed("name", hubName),
                Placeholder.unparsed("networks", Integer.toString(networks)),
                Placeholder.unparsed("children", Integer.toString(children))
        );
    }

    /**
     * Returns the error sent when changing variation on a Hub that still hosts networks (#27).
     */
    public Component errorHubHasNetworks(final CommandSender viewer, final String hubName, final int networks) {
        return get(
                viewer,
                MessageKey.ERROR_HUB_HAS_NETWORKS,
                Placeholder.unparsed("name", hubName),
                Placeholder.unparsed("networks", Integer.toString(networks))
        );
    }

    /**
     * Returns the error sent when deleting a network that still has connected child Aetherytes (#27).
     */
    public Component errorNetworkHasAetherytes(final CommandSender viewer, final String networkName, final int count) {
        return get(
                viewer,
                MessageKey.ERROR_NETWORK_HAS_AETHERYTES,
                Placeholder.unparsed("name", networkName),
                Placeholder.unparsed("count", Integer.toString(count))
        );
    }

    /**
     * Formats the button label for choosing a visibility tier (#24).
     */
    public Component visibilityOptionButtonLabel(
            final CommandSender viewer,
            final AetheryteVisibility visibility,
            final boolean current
    ) {
        final Component badge = current
                ? get(viewer, MessageKey.DIALOG_BUTTON_VISIBILITY_CURRENT_BADGE)
                : Component.empty();
        return get(
                viewer,
                MessageKey.DIALOG_BUTTON_VISIBILITY_OPTION,
                Placeholder.component("mode", visibilityLabel(viewer, visibility)),
                Placeholder.component("current", badge)
        );
    }

    /**
     * Formats the header for {@code /clickportals aetheryte list} (#74).
     */
    public Component commandAetheryteListHeader(
            final CommandSender viewer,
            final int total,
            final int page,
            final int totalPages
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_LIST_HEADER,
                Placeholder.unparsed("total", Integer.toString(total)),
                Placeholder.unparsed("page", Integer.toString(page)),
                Placeholder.unparsed("total_pages", Integer.toString(totalPages))
        );
    }

    /**
     * Formats a single entry line for {@code /clickportals aetheryte list} (#74).
     */
    public Component commandAetheryteListEntry(
            final CommandSender viewer,
            final Aetheryte aetheryte,
            final String ownerName
    ) {
        final String fullId = aetheryte.id().toString();
        final String shortId = fullId.substring(0, 8);
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_LIST_ENTRY,
                Placeholder.unparsed("id", fullId),
                Placeholder.unparsed("short_id", shortId),
                Placeholder.unparsed("name", aetheryte.name()),
                Placeholder.unparsed("variation", aetheryte.variation()),
                Placeholder.unparsed("world", aetheryte.worldName()),
                Placeholder.unparsed("x", Integer.toString(aetheryte.blockX())),
                Placeholder.unparsed("y", Integer.toString(aetheryte.blockY())),
                Placeholder.unparsed("z", Integer.toString(aetheryte.blockZ())),
                Placeholder.unparsed("owner", ownerName)
        );
    }

    /**
     * Formats detailed info for {@code /clickportals aetheryte get} (#74).
     */
    public Component commandAetheryteGetInfo(
            final CommandSender viewer,
            final Aetheryte aetheryte,
            final String ownerName,
            final AetheryteVisibility effectiveVisibility,
            final String networkDisplay
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_GET_INFO,
                Placeholder.unparsed("id", aetheryte.id().toString()),
                Placeholder.unparsed("name", aetheryte.name()),
                Placeholder.unparsed("variation", aetheryte.variation()),
                Placeholder.unparsed("world", aetheryte.worldName()),
                Placeholder.unparsed("x", Integer.toString(aetheryte.blockX())),
                Placeholder.unparsed("y", Integer.toString(aetheryte.blockY())),
                Placeholder.unparsed("z", Integer.toString(aetheryte.blockZ())),
                Placeholder.unparsed("owner", ownerName),
                Placeholder.component("visibility", visibilityLabel(viewer, effectiveVisibility)),
                Placeholder.unparsed("network", networkDisplay)
        );
    }

    /**
     * Formats the confirmation message for {@code /clickportals aetheryte place} (#74).
     */
    public Component commandAetherytePlaced(final CommandSender viewer, final Aetheryte placed) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_PLACED,
                Placeholder.unparsed("id", placed.id().toString()),
                Placeholder.unparsed("name", placed.name()),
                Placeholder.unparsed("world", placed.worldName()),
                Placeholder.unparsed("x", Integer.toString(placed.blockX())),
                Placeholder.unparsed("y", Integer.toString(placed.blockY())),
                Placeholder.unparsed("z", Integer.toString(placed.blockZ()))
        );
    }

    /**
     * Formats the confirmation message for {@code /clickportals aetheryte remove} (#74).
     */
    public Component commandAetheryteRemoved(final CommandSender viewer, final Aetheryte removed) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_REMOVED,
                Placeholder.unparsed("id", removed.id().toString()),
                Placeholder.unparsed("name", removed.name())
        );
    }

    /**
     * Formats the confirmation message for {@code /clickportals aetheryte set ... name} (#74).
     */
    public Component commandAetheryteSetName(
            final CommandSender viewer,
            final Aetheryte updated,
            final String oldName
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_SET_NAME,
                Placeholder.unparsed("id", updated.id().toString()),
                Placeholder.unparsed("old_name", oldName),
                Placeholder.unparsed("name", updated.name())
        );
    }

    /**
     * Formats the confirmation message for {@code /clickportals aetheryte set ... owner} (#74).
     */
    public Component commandAetheryteSetOwner(
            final CommandSender viewer,
            final Aetheryte updated,
            final String ownerName
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_SET_OWNER,
                Placeholder.unparsed("name", updated.name()),
                Placeholder.unparsed("owner", ownerName)
        );
    }

    /**
     * Formats the confirmation message for {@code /clickportals aetheryte set ... variation} (#74).
     */
    public Component commandAetheryteSetVariation(
            final CommandSender viewer,
            final Aetheryte updated,
            final String variationId
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_SET_VARIATION,
                Placeholder.unparsed("name", updated.name()),
                Placeholder.unparsed("variation", variationId)
        );
    }

    /**
     * Formats the confirmation message for {@code /clickportals aetheryte set ... location} (#74).
     */
    public Component commandAetheryteSetLocation(final CommandSender viewer, final Aetheryte updated) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_SET_LOCATION,
                Placeholder.unparsed("name", updated.name()),
                Placeholder.unparsed("world", updated.worldName()),
                Placeholder.unparsed("x", Integer.toString(updated.blockX())),
                Placeholder.unparsed("y", Integer.toString(updated.blockY())),
                Placeholder.unparsed("z", Integer.toString(updated.blockZ()))
        );
    }

    /**
     * Formats the confirmation message for {@code /clickportals aetheryte set ... visibility} (#74).
     */
    public Component commandAetheryteSetVisibility(
            final CommandSender viewer,
            final String targetName,
            final AetheryteVisibility visibility
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_SET_VISIBILITY,
                Placeholder.unparsed("name", targetName),
                Placeholder.component("visibility", visibilityLabel(viewer, visibility))
        );
    }

    /**
     * Formats the confirmation message for {@code /clickportals aetheryte set ... network} (#74).
     */
    public Component commandAetheryteSetNetwork(
            final CommandSender viewer,
            final Aetheryte updated,
            final String networkDisplay
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_SET_NETWORK,
                Placeholder.unparsed("name", updated.name()),
                Placeholder.unparsed("network", networkDisplay)
        );
    }

    /**
     * Formats the error message when an unknown world name is passed to a command (#74).
     */
    public Component commandAetheryteUnknownWorld(final CommandSender viewer, final String worldName) {
        return get(viewer, MessageKey.COMMAND_AETHERYTE_UNKNOWN_WORLD, Placeholder.unparsed("world", worldName));
    }

    /**
     * Formats the error message when an invalid visibility mode is passed to a command (#74).
     */
    public Component commandAetheryteInvalidVisibility(final CommandSender viewer, final String visibility) {
        return get(viewer, MessageKey.COMMAND_AETHERYTE_INVALID_VISIBILITY, Placeholder.unparsed("visibility", visibility));
    }

    /**
     * Formats the error message when {@code set ... network} is used on a non-network variation (#74).
     */
    public Component commandAetheryteNetworkVariationRequired(final CommandSender viewer, final String variationId) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_VARIATION_REQUIRED,
                Placeholder.unparsed("variation", variationId)
        );
    }

    /**
     * Formats the error message when moving a hub or network member across worlds is blocked (#74).
     */
    public Component commandAetheryteCrossWorldNetworkBlocked(final CommandSender viewer, final String name) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_CROSS_WORLD_NETWORK_BLOCKED,
                Placeholder.unparsed("name", name)
        );
    }

    /**
     * Formats the header for {@code /clickportals aetheryte network list} (#74).
     */
    public Component commandAetheryteNetworkListHeader(
            final CommandSender viewer,
            final int total,
            final int page,
            final int totalPages
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_LIST_HEADER,
                Placeholder.unparsed("total", Integer.toString(total)),
                Placeholder.unparsed("page", Integer.toString(page)),
                Placeholder.unparsed("total_pages", Integer.toString(totalPages))
        );
    }

    /**
     * Formats one network row for {@code /clickportals aetheryte network list} (#74).
     */
    public Component commandAetheryteNetworkListEntry(
            final CommandSender viewer,
            final AetheryteNetwork network,
            final String hubDisplay,
            final int childCount,
            final String ownerName
    ) {
        final String fullId = network.id().toString();
        final String shortId = fullId.substring(0, 8);
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_LIST_ENTRY,
                Placeholder.unparsed("id", fullId),
                Placeholder.unparsed("short_id", shortId),
                Placeholder.unparsed("name", network.name()),
                Placeholder.unparsed("world", network.worldName()),
                Placeholder.unparsed("hub", hubDisplay),
                Placeholder.unparsed("children", Integer.toString(childCount)),
                Placeholder.unparsed("owner", ownerName)
        );
    }

    /**
     * Formats detailed network info for {@code /clickportals aetheryte network get} (#74).
     */
    public Component commandAetheryteNetworkGetInfo(
            final CommandSender viewer,
            final AetheryteNetwork network,
            final String hubDisplay,
            final String ownerName,
            final int childCount,
            final String invitedDisplay
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_GET_INFO,
                Placeholder.unparsed("id", network.id().toString()),
                Placeholder.unparsed("name", network.name()),
                Placeholder.unparsed("world", network.worldName()),
                Placeholder.unparsed("hub", hubDisplay),
                Placeholder.unparsed("owner", ownerName),
                Placeholder.component("visibility", visibilityLabel(viewer, network.visibility())),
                Placeholder.unparsed("children", Integer.toString(childCount)),
                Placeholder.unparsed("invited", invitedDisplay)
        );
    }

    /**
     * Formats confirmation for {@code /clickportals aetheryte network create} (#74).
     */
    public Component commandAetheryteNetworkCreated(
            final CommandSender viewer,
            final AetheryteNetwork network,
            final String hubName
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_CREATED,
                Placeholder.unparsed("id", network.id().toString()),
                Placeholder.unparsed("name", network.name()),
                Placeholder.unparsed("hub", hubName)
        );
    }

    /**
     * Formats confirmation for {@code /clickportals aetheryte network delete} (#74).
     */
    public Component commandAetheryteNetworkDeleted(
            final CommandSender viewer,
            final AetheryteNetwork network,
            final int cascadeChildren
    ) {
        if (cascadeChildren > 0) {
            return get(
                    viewer,
                    MessageKey.COMMAND_AETHERYTE_NETWORK_DELETED_CASCADE,
                    Placeholder.unparsed("id", network.id().toString()),
                    Placeholder.unparsed("name", network.name()),
                    Placeholder.unparsed("children", Integer.toString(cascadeChildren))
            );
        }
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_DELETED,
                Placeholder.unparsed("id", network.id().toString()),
                Placeholder.unparsed("name", network.name())
        );
    }

    /**
     * Formats confirmation for {@code /clickportals aetheryte network rename} (#74).
     */
    public Component commandAetheryteNetworkRenamed(
            final CommandSender viewer,
            final AetheryteNetwork updated,
            final String oldName
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_RENAMED,
                Placeholder.unparsed("old_name", oldName),
                Placeholder.unparsed("name", updated.name())
        );
    }

    /**
     * Formats confirmation for {@code /clickportals aetheryte network set <id> owner} (#74).
     */
    public Component commandAetheryteNetworkSetOwner(
            final CommandSender viewer,
            final AetheryteNetwork updated,
            final String ownerName
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_SET_OWNER,
                Placeholder.unparsed("name", updated.name()),
                Placeholder.unparsed("owner", ownerName)
        );
    }

    /**
     * Formats confirmation for {@code /clickportals aetheryte network set <id> visibility} (#74).
     */
    public Component commandAetheryteNetworkSetVisibility(
            final CommandSender viewer,
            final AetheryteNetwork updated
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_SET_VISIBILITY,
                Placeholder.unparsed("name", updated.name()),
                Placeholder.component("visibility", visibilityLabel(viewer, updated.visibility()))
        );
    }

    /**
     * Formats confirmation for {@code /clickportals aetheryte network set <id> hub} (#74).
     */
    public Component commandAetheryteNetworkSetHub(
            final CommandSender viewer,
            final AetheryteNetwork updated,
            final Aetheryte hub
    ) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_SET_HUB,
                Placeholder.unparsed("name", updated.name()),
                Placeholder.unparsed("hub", hub.name()),
                Placeholder.unparsed("hub_id", hub.id().toString())
        );
    }

    /**
     * Formats confirmation for {@code /clickportals aetheryte network invite <id> add|remove} (#74).
     */
    public Component commandAetheryteNetworkInviteUpdated(
            final CommandSender viewer,
            final AetheryteNetwork updated,
            final String playerName,
            final boolean added
    ) {
        return get(
                viewer,
                added ? MessageKey.COMMAND_AETHERYTE_NETWORK_INVITE_ADDED : MessageKey.COMMAND_AETHERYTE_NETWORK_INVITE_REMOVED,
                Placeholder.unparsed("name", updated.name()),
                Placeholder.unparsed("player", playerName)
        );
    }

    /**
     * Formats error when a network Hub reassignment crosses worlds (#74).
     */
    public Component commandAetheryteNetworkWorldMismatch(final CommandSender viewer, final String worldName) {
        return get(
                viewer,
                MessageKey.COMMAND_AETHERYTE_NETWORK_WORLD_MISMATCH,
                Placeholder.unparsed("world", worldName)
        );
    }
}
