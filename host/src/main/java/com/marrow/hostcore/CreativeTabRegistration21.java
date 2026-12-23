package com.marrow.hostcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

final class CreativeTabRegistration21 {
    private static final int FIRST_CUSTOM_COLUMN = 7;
    private static final String BACKGROUND_PREFIX = "textures/gui/container/creative_inventory/tab_";
    private static final String BUILT_IN = "net/minecraft/core/registries/BuiltInRegistries";
    private static final String REGISTRY = "net/minecraft/core/Registry";
    private static final String RESOURCE_LOCATION = "net/minecraft/resources/ResourceLocation";
    private static final String TAB = "net/minecraft/world/item/CreativeModeTab";
    private static final String ROW = TAB + "$Row";
    private static final String BUILDER = TAB + "$Builder";
    private static final String GENERATOR = TAB + "$DisplayItemsGenerator";
    private static final String OUTPUT = TAB + "$Output";
    private static final String COMPONENT = "net/minecraft/network/chat/Component";
    private static final String MUTABLE_COMPONENT = "net/minecraft/network/chat/MutableComponent";
    private static final String ITEM = "net/minecraft/world/item/Item";
    private static final String ITEM_LIKE = "net/minecraft/world/level/ItemLike";
    private static final String STACK = "net/minecraft/world/item/ItemStack";
    private static final Comparator<CreativeTabLinks.Tab> TAB_ORDER = Comparator
        .comparing((CreativeTabLinks.Tab tab) -> tab.id.substring(0, tab.id.indexOf(':')))
        .thenComparingInt(tab -> tab.sortOrder)
        .thenComparing(tab -> tab.id);
    private static final Comparator<CreativeTabLinks.Entry> ENTRY_ORDER = Comparator
        .comparing((CreativeTabLinks.Entry entry) -> entry.tabId)
        .thenComparing(entry -> entry.sourceMod)
        .thenComparingLong(entry -> entry.order)
        .thenComparing(entry -> entry.itemId);

    private volatile List<Object> tabs = Collections.emptyList();
    private volatile Set<Object> members = Collections.emptySet();
    private final Set<String> installed = new HashSet<String>();

    boolean containsItem(Object item) {
        return members.contains(item);
    }

    List<Object> tabs() {
        return tabs;
    }

    static boolean hasCreativeLinks(List<byte[]> sourceSections, HostDiagRing diag) {
        boolean present = false;
        for (byte[] section : sourceSections) {
            if (section == null || section.length < 4 || Xxh64.le32(section, 0) != ItemDef88.MCNT_MAGIC) continue;
            try {
                CreativeTabLinks links = CreativeTabLinks.decode(section);
                present |= !links.entries.isEmpty() || !links.icons.isEmpty();
            } catch (IllegalArgumentException e) {
                diag.warn("MC21_CT_PARSE_FAIL", e.getMessage());
                return false;
            }
        }
        return present;
    }

    synchronized void register(List<byte[]> sourceSections, Map<String, Object> registeredItemsById,
            SymbolTable symbols, ClassLoader loader, HostDiagRing diag, boolean canPage, VirtualPackV2 virtualPack) {
        Map<String, CreativeTabLinks.Tab> definitions = new LinkedHashMap<String, CreativeTabLinks.Tab>();
        Map<String, String> icons = new LinkedHashMap<String, String>();
        List<CreativeTabLinks.Entry> entries = new ArrayList<CreativeTabLinks.Entry>();
        try {
            for (byte[] section : sourceSections) {
                CreativeTabLinks links = CreativeTabLinks.decode(section);
                Set<String> owned = new HashSet<String>();
                for (CreativeTabLinks.Tab tab : links.tabs) {
                    if (definitions.putIfAbsent(tab.id, tab) == null) owned.add(tab.id);
                }
                for (CreativeTabLinks.Icon icon : links.icons) {
                    if (owned.contains(icon.tabId)) icons.put(icon.tabId, icon.itemId);
                }
                entries.addAll(links.entries);
            }
        } catch (IllegalArgumentException e) {
            diag.warn("MC21_CT_PARSE_FAIL", e.getMessage());
            return;
        }
        if (entries.isEmpty() && icons.isEmpty()) return;
        entries.sort(ENTRY_ORDER);
        Bindings mc;
        try {
            mc = new Bindings(symbols, loader, diag);
        } catch (Throwable t) {
            rethrowFatal(t);
            diag.warn("MC21_CT_BIND_FAIL", "Cannot bind vanilla creative tab registration: " + t);
            return;
        }

        Map<String, List<Object>> listings = new LinkedHashMap<String, List<Object>>();
        Map<String, Set<Object>> seen = new LinkedHashMap<String, Set<Object>>();
        Set<String> linkedTabs = new HashSet<String>(icons.keySet());
        for (CreativeTabLinks.Entry entry : entries) {
            linkedTabs.add(entry.tabId);
            try {
                Object item = mc.lookup(mc.itemRegistry, entry.itemId);
                if (!mc.itemClass.isInstance(item) || "minecraft:air".equals(entry.itemId)) {
                    diag.warn("MC21_CT_MISSING_ITEM", "Unresolved item " + entry.itemId + " for " + entry.tabId);
                } else if (seen.computeIfAbsent(entry.tabId, ignored -> identitySet()).add(item)) {
                    listings.computeIfAbsent(entry.tabId, ignored -> new ArrayList<Object>()).add(item);
                }
            } catch (Throwable t) {
                rethrowFatal(t);
                diag.warn("MC21_CT_MISSING_ITEM", "Cannot resolve " + entry.itemId + ": " + t);
            }
        }
        Set<Object> nextMembers = identitySet();
        nextMembers.addAll(members);
        Set<Object> ownedItems = identitySet();
        ownedItems.addAll(registeredItemsById.values());
        List<Object> nextTabs = new ArrayList<Object>(tabs);
        List<CreativeTabLinks.Tab> candidates = new ArrayList<CreativeTabLinks.Tab>(definitions.values());
        candidates.sort(TAB_ORDER);
        for (CreativeTabLinks.Tab tab : candidates) {
            if (!linkedTabs.contains(tab.id) || tab.id.startsWith("minecraft:") || installed.contains(tab.id)) continue;
            List<Object> items = listings.get(tab.id);
            if (items == null || items.isEmpty()) {
                diag.warn("MC21_CT_EMPTY_TAB", "No resolved items for creative tab " + tab.id);
                continue;
            }
            if (!canPage) continue;
            Object icon = resolveIcon(mc, tab.id, icons.get(tab.id), items.get(0), diag);
            try {
                Object nativeTab = mc.register(tab, Math.addExact(FIRST_CUSTOM_COLUMN, nextTabs.size()), icon, items,
                    virtualPack, diag);
                installed.add(tab.id);
                nextTabs.add(nativeTab);
                addOwnedItems(nextMembers, items, ownedItems);
                diag.info("MC21_CT_REGISTERED", "Registered creative tab " + tab.id + " items=" + items.size());
            } catch (Throwable t) {
                rethrowFatal(t);
                diag.warn("MC21_CT_REG_FAIL", "Cannot register creative tab " + tab.id + ": " + t);
            }
        }
        for (Map.Entry<String, List<Object>> entry : listings.entrySet()) {
            String tabId = entry.getKey();
            if (installed.contains(tabId)) continue;
            try {
                Object nativeTab = tabId.startsWith("minecraft:") ? mc.lookup(mc.registry, tabId) : null;
                if (nativeTab == null || "minecraft:op_blocks".equals(tabId)
                        || ((Enum<?>) mc.getType.invoke(nativeTab)).ordinal() != 0) {
                    diag.warn("MC21_CT_UNSUPPORTED_TARGET", "Unavailable creative tab target " + tabId);
                } else if (CreativeTabBridge.appendCreativeEntries21(symbols, loader, nativeTab, entry.getValue(), diag)) {
                    installed.add(tabId);
                    addOwnedItems(nextMembers, entry.getValue(), ownedItems);
                }
            } catch (Throwable t) {
                rethrowFatal(t);
                diag.warn("MC21_CT_REG_FAIL", "Cannot append to creative tab " + tabId + ": " + t);
            }
        }
        tabs = Collections.unmodifiableList(nextTabs);
        members = Collections.unmodifiableSet(nextMembers);
    }

    private static Object resolveIcon(Bindings mc, String tabId, String iconId, Object firstItem, HostDiagRing diag) {
        if (iconId == null) return firstItem;
        try {
            if (!"minecraft:air".equals(iconId)) {
                Object icon = mc.lookup(mc.itemRegistry, iconId);
                if (mc.itemClass.isInstance(icon)) return icon;
            }
            diag.warn("MC21_CT_MISSING_ICON", "Unresolved icon " + iconId + " for " + tabId + "; using first resolved item");
        } catch (Throwable t) {
            rethrowFatal(t);
            diag.warn("MC21_CT_MISSING_ICON", "Cannot resolve icon " + iconId + " for " + tabId + ": " + t
                + "; using first resolved item");
        }
        return firstItem;
    }

    private static void addOwnedItems(Set<Object> out, List<Object> items, Set<Object> ownedItems) {
        for (Object item : items) {
            if (ownedItems.contains(item)) out.add(item);
        }
    }

    private static Set<Object> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
    }

    private static String descriptor(String owner) {
        return "L" + owner + ";";
    }

    private static void rethrowFatal(Throwable t) {
        if (t instanceof VirtualMachineError) throw (VirtualMachineError) t;
        if (t instanceof ThreadDeath) throw (ThreadDeath) t;
    }

    private static final class Bindings {
        final Class<?> itemClass;
        final Class<?> generatorClass;
        final Object registry;
        final Object itemRegistry;
        final Object top;
        final MethodHandle parseId;
        final MethodHandle containsKey;
        final MethodHandle get;
        final MethodHandle getType;
        final MethodHandle translatable;
        final MethodHandle tabBuilder;
        final MethodHandle title;
        final MethodHandle icon;
        final MethodHandle displayItems;
        final MethodHandle backgroundTexture;
        final MethodHandle build;
        final MethodHandle register;
        final MethodHandle accept;
        final MethodHandle stack;
        final MethodHandle generatorEntry;

        Bindings(SymbolTable symbols, ClassLoader loader, HostDiagRing diag) throws Throwable {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            itemClass = mappedClass(symbols, loader, ITEM);
            generatorClass = mappedClass(symbols, loader, GENERATOR);
            registry = readStaticField(symbols, loader, BUILT_IN, "CREATIVE_MODE_TAB");
            itemRegistry = readStaticField(symbols, loader, BUILT_IN, "ITEM");
            top = readStaticField(symbols, loader, ROW, "TOP");
            parseId = symbols.bindMethod(loader, lookup, RESOURCE_LOCATION, "parse",
                "(Ljava/lang/String;)" + descriptor(RESOURCE_LOCATION), true);
            containsKey = symbols.bindMethod(loader, lookup, REGISTRY, "containsKey",
                "(" + descriptor(RESOURCE_LOCATION) + ")Z", false);
            get = symbols.bindMethod(loader, lookup, REGISTRY, "get",
                "(" + descriptor(RESOURCE_LOCATION) + ")Ljava/lang/Object;", false);
            getType = symbols.bindMethod(loader, lookup, TAB, "getType", "()" + descriptor(TAB + "$Type"), false);
            translatable = symbols.bindMethod(loader, lookup, COMPONENT, "translatable",
                "(Ljava/lang/String;)" + descriptor(MUTABLE_COMPONENT), true);
            tabBuilder = symbols.bindMethod(loader, lookup, TAB, "builder",
                "(" + descriptor(ROW) + "I)" + descriptor(BUILDER), true);
            title = symbols.bindMethod(loader, lookup, BUILDER, "title",
                "(" + descriptor(COMPONENT) + ")" + descriptor(BUILDER), false);
            icon = symbols.bindMethod(loader, lookup, BUILDER, "icon",
                "(Ljava/util/function/Supplier;)" + descriptor(BUILDER), false);
            displayItems = symbols.bindMethod(loader, lookup, BUILDER, "displayItems",
                "(" + descriptor(GENERATOR) + ")" + descriptor(BUILDER), false);
            MethodHandle background = null;
            try {
                background = symbols.bindMethod(loader, lookup, BUILDER, "backgroundTexture",
                    "(" + descriptor(RESOURCE_LOCATION) + ")" + descriptor(BUILDER), false);
            } catch (RuntimeException | LinkageError e) {
                diag.warn("MC21_CT_BACKGROUND_BIND_FAIL", "Cannot bind vanilla creative tab background: " + e);
            }
            backgroundTexture = background;
            build = symbols.bindMethod(loader, lookup, BUILDER, "build", "()" + descriptor(TAB), false);
            register = symbols.bindMethod(loader, lookup, REGISTRY, "register",
                "(" + descriptor(REGISTRY) + descriptor(RESOURCE_LOCATION) + "Ljava/lang/Object;)Ljava/lang/Object;", true);
            accept = symbols.bindMethod(loader, lookup, OUTPUT, "accept", "(" + descriptor(ITEM_LIKE) + ")V", false);
            stack = symbols.bindMethod(loader, lookup, STACK, "<init>", "(" + descriptor(ITEM_LIKE) + "I)V", false);
            generatorEntry = lookup.findVirtual(BiConsumer.class, "accept",
                MethodType.methodType(void.class, Object.class, Object.class));
        }

        Object lookup(Object targetRegistry, String name) throws Throwable {
            Object key = parseId.invoke(name);
            return (boolean) containsKey.invoke(targetRegistry, key) ? get.invoke(targetRegistry, key) : null;
        }

        Object register(CreativeTabLinks.Tab tab, int syntheticColumn, Object iconItem, List<Object> members,
                VirtualPackV2 virtualPack, HostDiagRing diag) throws Throwable {
            if (tab.title.isEmpty()) {
                throw new IllegalArgumentException("empty or invalid title translation key");
            }
            Object id = parseId.invoke(tab.id);
            if ((boolean) containsKey.invoke(registry, id)) {
                throw new IllegalArgumentException("duplicate registry key");
            }
            Supplier<Object> nativeIcon = () -> {
                try {
                    return stack.invoke(iconItem, 1);
                } catch (Throwable t) {
                    rethrowFatal(t);
                    throw new IllegalStateException("Cannot create creative tab icon for " + tab.id, t);
                }
            };
            BiConsumer<Object, Object> materializeItems = (parameters, output) -> {
                for (Object item : members) {
                    try {
                        accept.invoke(output, item);
                    } catch (Throwable t) {
                        rethrowFatal(t);
                        throw new IllegalStateException("Cannot generate creative tab contents for " + tab.id, t);
                    }
                }
            };
            Object generator = MethodHandleProxies.asInterfaceInstance(generatorClass,
                generatorEntry.bindTo(materializeItems));
            Object builder = tabBuilder.invoke(top, syntheticColumn);
            builder = title.invoke(builder, translatable.invoke(tab.title));
            builder = icon.invoke(builder, nativeIcon);
            builder = displayItems.invoke(builder, generator);
            if (backgroundTexture != null) {
                int separator = tab.id.indexOf(':');
                String namespace = tab.id.substring(0, separator);
                String path = BACKGROUND_PREFIX + tab.id.substring(separator + 1) + ".png";
                try {
                    if (virtualPack.resourceExists(false, namespace, path)) {
                        builder = backgroundTexture.invoke(builder, parseId.invoke(namespace + ":" + path));
                    }
                } catch (Throwable t) {
                    rethrowFatal(t);
                    diag.warn("MC21_CT_BACKGROUND_FAIL", "Cannot apply creative tab background for " + tab.id + ": " + t);
                }
            }
            return register.invoke(registry, id, build.invoke(builder));
        }

        private static Class<?> mappedClass(SymbolTable symbols, ClassLoader loader, String name)
                throws ClassNotFoundException {
            String mapped = symbols.findClass(name);
            if (mapped == null) {
                throw new ClassNotFoundException("Missing Mojang class mapping: " + name);
            }
            return Class.forName(mapped.replace('/', '.'), false, loader);
        }

        private static Object readStaticField(SymbolTable symbols, ClassLoader loader, String owner, String name)
                throws ReflectiveOperationException {
            SymbolTable.Entry mapping = symbols.findField(owner, name);
            if (mapping == null) {
                throw new NoSuchFieldException("Missing Mojang field mapping: " + owner + "." + name);
            }
            java.lang.reflect.Field field = mappedClass(symbols, loader, owner).getField(mapping.name());
            if (!Modifier.isStatic(field.getModifiers())) {
                throw new NoSuchFieldException("Not a static field: " + owner + "." + name);
            }
            return field.get(null);
        }
    }
}
