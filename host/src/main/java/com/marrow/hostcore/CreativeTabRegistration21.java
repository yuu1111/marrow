package com.marrow.hostcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

final class CreativeTabRegistration21 {
    static final int FLAG_CANONICAL_IDS = 0x8000;
    private static final int TBL_CREATIVE_TAB = 12;
    private static final int TAB_STRIDE = 32;
    private static final int FIRST_CUSTOM_COLUMN = 7;
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");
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
    private static final Comparator<TabDef> TAB_ORDER = Comparator
        .comparing((TabDef tab) -> tab.namespace)
        .thenComparingInt(tab -> tab.sortOrder)
        .thenComparing(tab -> tab.id);

    private final Map<String, RegisteredTab> registered = new LinkedHashMap<String, RegisteredTab>();
    private volatile Published published = new Published(Collections.emptyList(), Collections.emptySet());

    boolean containsItem(Object item) {
        return published.members.contains(item);
    }

    List<Object> tabs() {
        return published.tabs;
    }

    static boolean hasMarkedTabs(List<byte[]> sourceSections) {
        for (byte[] section : sourceSections) {
            try {
                int count = checkedTabCount(section);
                int offset = (int) u32(section, tabDirectory());
                for (int i = 0; i < count; i++) {
                    int at = offset + i * TAB_STRIDE;
                    if ((u16(section, at + 30) & FLAG_CANONICAL_IDS) != 0) {
                        long poolOffset = u32(section, 24);
                        long poolLength = u32(section, 28);
                        String id = readText(section, poolOffset, poolLength, at + 8);
                        if (validTabId(section, at, id)) {
                            return true;
                        }
                    }
                }
            } catch (IllegalArgumentException ignored) {
                // The registry path diagnoses invalid sections when another section opts in.
            }
        }
        return false;
    }

    synchronized void register(List<byte[]> sourceSections, Map<String, Object> registeredItemsById,
            SymbolTable symbols, ClassLoader loader, HostDiagRing diag) {
        Map<String, TabDef> rows = new LinkedHashMap<String, TabDef>();
        for (byte[] section : sourceSections) {
            try {
                readTabs(section, rows, diag);
            } catch (IllegalArgumentException e) {
                diag.warn("MC21_CT_PARSE_FAIL", e.getMessage());
            }
        }
        List<TabDef> selected = new ArrayList<TabDef>();
        Set<Integer> ambiguousTabIds = new HashSet<Integer>();
        Set<Integer> seenTabIds = new HashSet<Integer>();
        for (TabDef row : rows.values()) {
            if (!seenTabIds.add(row.foldedId)) {
                ambiguousTabIds.add(row.foldedId);
            }
            if ((row.flags & FLAG_CANONICAL_IDS) != 0 && !registered.containsKey(row.id)) {
                selected.add(row);
            }
        }
        if (selected.isEmpty()) {
            return;
        }
        Collections.sort(selected, TAB_ORDER);

        Map<Integer, TabDef> wantedTabs = new HashMap<Integer, TabDef>();
        Set<Integer> wantedIcons = new HashSet<Integer>();
        for (TabDef tab : selected) {
            if (ambiguousTabIds.contains(tab.foldedId)) {
                diag.warn("MC21_CT_AMBIGUOUS_TAB", "Ambiguous canonical tab reference: " + tab.id);
                continue;
            }
            wantedTabs.put(tab.foldedId, tab);
            wantedIcons.add(tab.iconId);
        }
        if (wantedTabs.isEmpty()) {
            return;
        }

        Set<String> seenItems = new HashSet<String>();
        Map<Integer, ItemDef88> icons = new HashMap<Integer, ItemDef88>();
        Set<Integer> ambiguousIcons = new HashSet<Integer>();
        Map<Integer, List<ItemDef88>> memberships = new HashMap<Integer, List<ItemDef88>>();
        for (byte[] section : sourceSections) {
            ItemDef88[] items;
            try {
                items = ItemDef88.decodeTableFromMcnt(section);
            } catch (IllegalArgumentException e) {
                diag.warn("MC21_CT_PARSE_FAIL", "Cannot resolve tab items: " + e.getMessage());
                return;
            }
            for (ItemDef88 item : items) {
                if (!ID.matcher(item.id).matches() || !seenItems.add(item.id)) {
                    continue;
                }
                int iconKey = foldId(Xxh64.hash(item.id));
                if (wantedIcons.contains(iconKey) && icons.putIfAbsent(iconKey, item) != null) {
                    ambiguousIcons.add(iconKey);
                }
                TabDef target = wantedTabs.get(item.tabId);
                // A legacy item from another namespace must not join a proof tab by numeric coincidence.
                if (target != null && item.id.startsWith(target.namespace + ":")) {
                    memberships.computeIfAbsent(item.tabId, ignored -> new ArrayList<ItemDef88>()).add(item);
                }
            }
        }

        Bindings mc;
        try {
            mc = new Bindings(symbols, loader);
        } catch (Throwable t) {
            rethrowFatal(t);
            diag.warn("MC21_CT_BIND_FAIL", "Cannot bind vanilla creative tab registration: " + t);
            return;
        }
        for (TabDef tab : selected) {
            if (!wantedTabs.containsKey(tab.foldedId)) {
                continue;
            }
            if (ambiguousIcons.contains(tab.iconId)) {
                diag.warn("MC21_CT_AMBIGUOUS_ICON", "Ambiguous canonical icon reference for " + tab.id);
                continue;
            }
            Object icon = resolveItem(icons.get(tab.iconId), registeredItemsById, mc.itemClass);
            if (icon == null) {
                diag.warn("MC21_CT_MISSING_ICON", "Unresolved canonical icon for " + tab.id + ": " + tab.iconId);
                continue;
            }
            List<Object> members = new ArrayList<Object>();
            Set<Object> seenMembers = newIdentitySet();
            List<ItemDef88> memberDefs = memberships.getOrDefault(tab.foldedId, Collections.emptyList());
            boolean unresolved = false;
            for (ItemDef88 member : memberDefs) {
                Object item = resolveItem(member, registeredItemsById, mc.itemClass);
                if (item == null) {
                    diag.warn("MC21_CT_MISSING_ITEM", "Unresolved member " + member.id + " for " + tab.id);
                    unresolved = true;
                } else if (seenMembers.add(item)) {
                    members.add(item);
                }
            }
            if (unresolved) {
                continue;
            }
            try {
                Object nativeTab = mc.register(tab, Math.addExact(FIRST_CUSTOM_COLUMN, registered.size()), icon, members);
                registered.put(tab.id, new RegisteredTab(tab, nativeTab, members));
                diag.info("MC21_CT_REGISTERED", "Registered creative tab " + tab.id + " items=" + members.size());
            } catch (Throwable t) {
                rethrowFatal(t);
                diag.warn("MC21_CT_REG_FAIL", "Cannot register creative tab " + tab.id + ": " + t);
            }
        }
        publish();
    }

    private void publish() {
        List<RegisteredTab> sorted = new ArrayList<RegisteredTab>(registered.values());
        Collections.sort(sorted, (a, b) -> TAB_ORDER.compare(a.def, b.def));
        List<Object> tabs = new ArrayList<Object>(sorted.size());
        Set<Object> members = newIdentitySet();
        for (RegisteredTab tab : sorted) {
            tabs.add(tab.nativeTab);
            members.addAll(tab.members);
        }
        published = new Published(Collections.unmodifiableList(tabs), Collections.unmodifiableSet(members));
    }

    private static Set<Object> newIdentitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
    }

    private static Object resolveItem(ItemDef88 def, Map<String, Object> items, Class<?> itemClass) {
        if (def == null || def.idHash != Xxh64.hash(def.id)) {
            return null;
        }
        Object item = items.get(def.id);
        return itemClass.isInstance(item) ? item : null;
    }

    private static int foldId(long hash) {
        int folded = (int) ((hash ^ (hash >>> 28)) & 0x0FFF_FFFFL);
        return folded == 0 ? 1 : folded;
    }

    private static void readTabs(byte[] raw, Map<String, TabDef> out, HostDiagRing diag) {
        int count = checkedTabCount(raw);
        if (count == 0) {
            return;
        }
        int offset = (int) u32(raw, tabDirectory());
        long poolOffset = u32(raw, 24);
        long poolLength = u32(raw, 28);
        for (int i = 0; i < count; i++) {
            int at = offset + i * TAB_STRIDE;
            int flags = u16(raw, at + 30);
            String id = readText(raw, poolOffset, poolLength, at + 8);
            long hash = Xxh64.le64(raw, at);
            if (!validTabId(raw, at, id)) {
                if ((flags & FLAG_CANONICAL_IDS) != 0) {
                    diag.warn("MC21_CT_PARSE_FAIL", "Invalid canonical tab identifier at row " + i);
                }
                continue;
            }
            TabDef tab = new TabDef(id, foldId(hash), readText(raw, poolOffset, poolLength, at + 16),
                Xxh64.le32(raw, at + 24), u16(raw, at + 28), flags);
            out.putIfAbsent(id, tab);
        }
    }

    private static boolean validTabId(byte[] raw, int at, String id) {
        return ID.matcher(id).matches() && Xxh64.hash(id) == Xxh64.le64(raw, at);
    }

    private static int checkedTabCount(byte[] raw) {
        if (raw == null || raw.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || Xxh64.le32(raw, 0) != ItemDef88.MCNT_MAGIC
                || Xxh64.le32(raw, 4) != ItemDef88.MCNT_VERSION
                || Xxh64.le32(raw, 12) != ItemDef88.MCNT_TABLE_COUNT) {
            throw new IllegalArgumentException("Invalid MCNT header for creative tabs");
        }
        long total = Xxh64.le64(raw, 16);
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > raw.length) {
            throw new IllegalArgumentException("Invalid MCNT size for creative tabs");
        }
        int dir = tabDirectory();
        long offset = u32(raw, dir);
        long count = u32(raw, dir + 4);
        int stride = Xxh64.le32(raw, dir + 8);
        if (count == 0 && offset == 0 && (stride == 0 || stride == TAB_STRIDE)) {
            return 0;
        }
        if (stride != TAB_STRIDE || !validRange(offset, count * TAB_STRIDE, total)) {
            throw new IllegalArgumentException("Invalid MCNT creative tab table range");
        }
        long poolOffset = u32(raw, 24);
        long poolLength = u32(raw, 28);
        if (!validRange(poolOffset, poolLength, total)) {
            throw new IllegalArgumentException("Invalid MCNT creative tab string pool range");
        }
        return (int) count;
    }

    private static int tabDirectory() {
        return ItemDef88.MCNT_HEADER_BYTES + TBL_CREATIVE_TAB * ItemDef88.MCNT_DIR_ENTRY_BYTES;
    }

    private static boolean validRange(long offset, long length, long total) {
        return (length == 0 && offset == 0) || (offset >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES
            && offset <= total && length <= total - offset);
    }

    private static String readText(byte[] raw, long poolOffset, long poolLength, int ref) {
        long offset = u32(raw, ref);
        long length = u32(raw, ref + 4);
        if (length == 0 || offset > poolLength || length > poolLength - offset) {
            return "";
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(
                ByteBuffer.wrap(raw, (int) (poolOffset + offset), (int) length)).toString();
        } catch (CharacterCodingException e) {
            return "";
        }
    }

    private static int u16(byte[] raw, int at) {
        return (raw[at] & 0xff) | ((raw[at + 1] & 0xff) << 8);
    }

    private static long u32(byte[] raw, int at) {
        return Integer.toUnsignedLong(Xxh64.le32(raw, at));
    }

    private static String descriptor(String owner) {
        return "L" + owner + ";";
    }

    private static void rethrowFatal(Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        if (t instanceof ThreadDeath) {
            throw (ThreadDeath) t;
        }
    }

    private static final class TabDef {
        final String id;
        final String namespace;
        final int foldedId;
        final String title;
        final int iconId;
        final int sortOrder;
        final int flags;

        TabDef(String id, int foldedId, String title, int iconId, int sortOrder, int flags) {
            this.id = id;
            this.namespace = id.substring(0, id.indexOf(':'));
            this.foldedId = foldedId;
            this.title = title;
            this.iconId = iconId;
            this.sortOrder = sortOrder;
            this.flags = flags;
        }
    }

    private static final class RegisteredTab {
        final TabDef def;
        final Object nativeTab;
        final List<Object> members;

        RegisteredTab(TabDef def, Object nativeTab, List<Object> members) {
            this.def = def;
            this.nativeTab = nativeTab;
            this.members = members;
        }
    }

    private static final class Published {
        final List<Object> tabs;
        final Set<Object> members;

        Published(List<Object> tabs, Set<Object> members) {
            this.tabs = tabs;
            this.members = members;
        }
    }

    private static final class Bindings {
        final Class<?> itemClass;
        final Class<?> generatorClass;
        final Object registry;
        final Object top;
        final MethodHandle parseId;
        final MethodHandle containsKey;
        final MethodHandle translatable;
        final MethodHandle tabBuilder;
        final MethodHandle title;
        final MethodHandle icon;
        final MethodHandle displayItems;
        final MethodHandle build;
        final MethodHandle register;
        final MethodHandle accept;
        final MethodHandle stack;
        final MethodHandle generatorEntry;

        Bindings(SymbolTable symbols, ClassLoader loader) throws Throwable {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            itemClass = mappedClass(symbols, loader, ITEM);
            generatorClass = mappedClass(symbols, loader, GENERATOR);
            registry = readStaticField(symbols, loader, BUILT_IN, "CREATIVE_MODE_TAB");
            top = readStaticField(symbols, loader, ROW, "TOP");
            parseId = symbols.bindMethod(loader, lookup, RESOURCE_LOCATION, "parse",
                "(Ljava/lang/String;)" + descriptor(RESOURCE_LOCATION), true);
            containsKey = symbols.bindMethod(loader, lookup, REGISTRY, "containsKey",
                "(" + descriptor(RESOURCE_LOCATION) + ")Z", false);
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
            build = symbols.bindMethod(loader, lookup, BUILDER, "build", "()" + descriptor(TAB), false);
            register = symbols.bindMethod(loader, lookup, REGISTRY, "register",
                "(" + descriptor(REGISTRY) + descriptor(RESOURCE_LOCATION) + "Ljava/lang/Object;)Ljava/lang/Object;", true);
            accept = symbols.bindMethod(loader, lookup, OUTPUT, "accept", "(" + descriptor(ITEM_LIKE) + ")V", false);
            stack = symbols.bindMethod(loader, lookup, STACK, "<init>", "(" + descriptor(ITEM_LIKE) + "I)V", false);
            generatorEntry = lookup.findVirtual(BiConsumer.class, "accept",
                MethodType.methodType(void.class, Object.class, Object.class));
        }

        Object register(TabDef tab, int syntheticColumn, Object iconItem, List<Object> members) throws Throwable {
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
