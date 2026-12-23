package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class CreativeTabLinks {
    private static final int DIR_START = ItemDef88.MCNT_HEADER_BYTES;
    private static final int DATA_START = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
    private static final int DIGEST_AT = 32;
    private static final int FLAG_DIGEST = 1;
    private static final int FLAG_MSHP = 1 << 1;
    private static final int FLAG_MSH2 = 1 << 2;
    private static final int FLAG_MBSP = 1 << 3;
    private static final int FLAG_MCTL = 1 << 4;
    private static final int TAB_TABLE = 12;
    private static final int TAB_BYTES = 32;
    private static final int MCTL_MAGIC = 0x4C54434D;
    private static final int MCTL_VERSION = 1;
    private static final int MCTL_HEADER = 16;
    private static final int ICON_BYTES = 16;
    private static final int ENTRY_BYTES = 28;
    private static final int[] BASE_STRIDES = {48, 88, 56, 48, 56, 40, 32, 32, 40, 40, 64, 48, TAB_BYTES, 32, 56, 32};

    final List<Tab> tabs;
    final List<Icon> icons;
    final List<Entry> entries;

    private CreativeTabLinks(List<Tab> tabs, List<Icon> icons, List<Entry> entries) {
        this.tabs = Collections.unmodifiableList(tabs);
        this.icons = Collections.unmodifiableList(icons);
        this.entries = Collections.unmodifiableList(entries);
    }

    static final class Tab {
        final String id;
        final String title;
        final int sortOrder;

        private Tab(String id, String title, int sortOrder) {
            this.id = id;
            this.title = title;
            this.sortOrder = sortOrder;
        }
    }

    static final class Icon {
        final String tabId;
        final String itemId;

        private Icon(String tabId, String itemId) {
            this.tabId = tabId;
            this.itemId = itemId;
        }
    }

    static final class Entry {
        final String tabId;
        final String itemId;
        final String sourceMod;
        final long order;

        private Entry(String tabId, String itemId, String sourceMod, long order) {
            this.tabId = tabId;
            this.itemId = itemId;
            this.sourceMod = sourceMod;
            this.order = order;
        }
    }

    static CreativeTabLinks decode(byte[] raw) {
        if (raw == null || raw.length < DATA_START) {
            throw invalid("truncated MCNT header or directory");
        }
        if (Xxh64.le32(raw, 0) != ItemDef88.MCNT_MAGIC) {
            throw invalid("invalid MCNT magic");
        }
        int version = Xxh64.le32(raw, 4);
        if (!ItemDef88.isSupportedMcntVersion(version)) {
            throw invalid("unsupported MCNT version " + version);
        }
        int flags = Xxh64.le32(raw, 8);
        boolean linked = version == ItemDef88.MCNT_VERSION_V2;
        if (linked != ((flags & FLAG_MCTL) != 0)) {
            throw invalid("MCNT version and creative links flag disagree");
        }
        if (Xxh64.le32(raw, 12) != BASE_STRIDES.length) {
            throw invalid("invalid MCNT table count");
        }
        long total = Xxh64.le64(raw, 16);
        if (total < DATA_START || total > raw.length) {
            throw invalid("MCNT total size is out of bounds");
        }
        long poolAt = u32(raw, 24);
        long poolBytes = u32(raw, 28);
        int tabDir = directory(TAB_TABLE);
        long tabAt = u32(raw, tabDir);
        long tabCount = u32(raw, tabDir + 4);
        long linksAt = u32(raw, tabDir + 12);
        if (!linked) {
            if (tabAt == 0 && tabCount == 0 && Xxh64.le32(raw, tabDir + 8) == 0) {
                return new CreativeTabLinks(Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
            }
            if (Xxh64.le32(raw, tabDir + 8) != TAB_BYTES) {
                throw invalid("invalid legacy creative tab stride");
            }
            Ranges ranges = new Ranges(total);
            ranges.add(poolAt, poolBytes, "string pool");
            ranges.add(tabAt, tabCount * TAB_BYTES, "creative tab table");
            List<Tab> tabs = readTabs(new Pool(raw, (int) poolAt, (int) poolBytes), (int) tabAt, (int) tabCount, false);
            return new CreativeTabLinks(tabs, Collections.emptyList(), Collections.emptyList());
        }

        int at = extensionStart(linksAt, DATA_START, total, MCTL_HEADER, "MCTL");
        if (Xxh64.le32(raw, at) != MCTL_MAGIC) {
            throw invalid("invalid MCTL magic");
        }
        int sectionVersion = Xxh64.le32(raw, at + 4);
        if (sectionVersion != MCTL_VERSION) {
            throw invalid("unsupported MCTL section version " + sectionVersion);
        }
        long iconCount = u32(raw, at + 8);
        long entryCount = u32(raw, at + 12);
        if ((iconCount == 0 && entryCount == 0) || iconCount > tabCount
                || linksAt + MCTL_HEADER + iconCount * ICON_BYTES + entryCount * ENTRY_BYTES != total) {
            throw invalid("invalid MCTL row counts or trailing length");
        }

        Ranges ranges = new Ranges(total);
        ranges.add(poolAt, poolBytes, "string pool");
        for (int table = 0; table < BASE_STRIDES.length; table++) {
            int dir = directory(table);
            int stride = BASE_STRIDES[table];
            if (Xxh64.le32(raw, dir + 8) != stride) {
                throw invalid("invalid MCNT base stride for table " + table);
            }
            ranges.add(u32(raw, dir), u32(raw, dir + 4) * stride, "base table " + table);
        }
        checkPreviousExtensions(raw, flags, ranges, linksAt);
        ranges.add(linksAt, total - linksAt, "MCTL");
        if ((flags & FLAG_DIGEST) == 0) {
            throw invalid("MCNT v2 requires the digest flag");
        }
        byte[] digest = new Blake3.Hasher().update(raw, 0, DIGEST_AT)
            .update(raw, DIR_START, (int) total - DIR_START).digest();
        if (!Blake3.constantTimeEquals(digest, 0, raw, DIGEST_AT, Blake3.DIGEST_LEN)) {
            throw invalid("MCNT BLAKE3 digest mismatch");
        }

        Pool pool = new Pool(raw, (int) poolAt, (int) poolBytes);
        List<Tab> tabs = readTabs(pool, (int) tabAt, (int) tabCount, true);
        Set<String> localTabs = new HashSet<String>();
        if (iconCount > 0) {
            for (Tab tab : tabs) {
                localTabs.add(tab.id);
            }
        }
        List<Icon> icons = new ArrayList<Icon>();
        at += MCTL_HEADER;
        String previousTab = null;
        for (int i = 0; i < iconCount; i++, at += ICON_BYTES) {
            String tab = pool.identifier(at, false);
            String item = pool.identifier(at + 8, false);
            if (!localTabs.contains(tab)) {
                throw invalid("icon has no local tab definition: " + tab);
            }
            if (previousTab != null && previousTab.compareTo(tab) >= 0) {
                throw invalid("icon rows are not in strictly ascending tab ID order");
            }
            previousTab = tab;
            icons.add(new Icon(tab, item));
        }
        List<Entry> entries = new ArrayList<Entry>();
        Entry previousEntry = null;
        for (int i = 0; i < entryCount; i++, at += ENTRY_BYTES) {
            Entry entry = new Entry(pool.identifier(at, false), pool.identifier(at + 8, false),
                pool.identifier(at + 16, true), u32(raw, at + 24));
            if (previousEntry != null && compare(previousEntry, entry) >= 0) {
                throw invalid("entry rows are not in strictly ascending tab, source mod, order, item ID order");
            }
            previousEntry = entry;
            entries.add(entry);
        }
        return new CreativeTabLinks(tabs, icons, entries);
    }

    private static List<Tab> readTabs(Pool pool, int at, int count, boolean linked) {
        List<Tab> tabs = new ArrayList<Tab>();
        long previousHash = 0L;
        for (int i = 0; i < count; i++, at += TAB_BYTES) {
            long hash = Xxh64.le64(pool.raw, at);
            if (linked && i > 0 && Long.compareUnsigned(previousHash, hash) > 0) {
                throw invalid("creative tab definitions are not sorted by unsigned ID hash");
            }
            previousHash = hash;
            String id;
            try {
                id = pool.identifier(at + 8, false);
            } catch (IllegalArgumentException e) {
                // A fused v2 pack can still carry unrelated legacy tab names. MCTL references remain strict.
                if (linked && Xxh64.hash(pool.text(at + 8)) != hash) {
                    throw invalid("creative tab ID hash does not match its definition");
                }
                continue;
            }
            if (Xxh64.hash(id) != hash) {
                if (linked) throw invalid("creative tab ID hash does not match " + id);
                continue;
            }
            String title;
            try {
                title = pool.text(at + 16);
            } catch (IllegalArgumentException e) {
                if (linked) {
                    throw e;
                }
                title = "";
            }
            tabs.add(new Tab(id, title, u16(pool.raw, at + 28)));
        }
        return tabs;
    }

    private static void checkPreviousExtensions(byte[] raw, int flags, Ranges ranges, long linksAt) {
        long baseEnd = ranges.end;
        if ((flags & FLAG_MSHP) != 0) {
            int at = extensionStart(u32(raw, directory(0) + 12), baseEnd, linksAt, 16, "MSHP");
            long count = u32(raw, at + 4);
            if (Xxh64.le32(raw, at) != 0x4D534850 || Xxh64.le32(raw, at + 8) != 16
                    || count > u32(raw, directory(0) + 4)) {
                throw invalid("invalid MSHP header before MCTL");
            }
            ranges.add(at, 16 + count * 16, "MSHP");
        }
        if ((flags & FLAG_MSH2) != 0) {
            int at = extensionStart(u32(raw, directory(1) + 12), baseEnd, linksAt, Msh2ShapeReader.HEADER_BYTES, "MSH2");
            if (Xxh64.le32(raw, at) != Msh2ShapeReader.MAGIC
                    || u16(raw, at + 4) != Msh2ShapeReader.VERSION || u16(raw, at + 6) != 0) {
                throw invalid("invalid MSH2 header before MCTL");
            }
            long size = Msh2ShapeReader.MIN_BYTES + u32(raw, at + 8) * Msh2ShapeReader.INDEX_ENTRY_BYTES
                + u32(raw, at + 12) * Msh2ShapeReader.BOX_BYTES;
            ranges.add(at, size, "MSH2");
        }
        if ((flags & FLAG_MBSP) != 0) {
            int at = extensionStart(u32(raw, directory(15) + 12), baseEnd, linksAt, ProxyBlockFactory.MBSP_HEADER_BYTES, "MBSP");
            long count = u32(raw, at + 4);
            long indexCount = u32(raw, at + 12);
            if (Xxh64.le32(raw, at) != ProxyBlockFactory.MBSP_MAGIC
                    || Xxh64.le32(raw, at + 8) != ProxyBlockFactory.MBSP_ENTRY_BYTES
                    || count > u32(raw, directory(0) + 4) || indexCount > ProxyBlockFactory.MBSP_MAX_INDEX_COUNT) {
                throw invalid("invalid MBSP header before MCTL");
            }
            long size = ProxyBlockFactory.MBSP_HEADER_BYTES + count * ProxyBlockFactory.MBSP_ENTRY_BYTES
                + indexCount * ProxyBlockFactory.MBSP_INDEX_BYTES;
            ranges.add(at, size, "MBSP");
        }
    }

    private static int extensionStart(long at, long min, long limit, int header, String name) {
        if (at < min || (at & 7) != 0 || at > limit - header) {
            throw invalid(name + " offset is unaligned or out of bounds");
        }
        return (int) at;
    }

    private static int compare(Entry a, Entry b) {
        int c = a.tabId.compareTo(b.tabId);
        if (c == 0) c = a.sourceMod.compareTo(b.sourceMod);
        if (c == 0) c = Long.compare(a.order, b.order);
        if (c == 0) c = a.itemId.compareTo(b.itemId);
        return c;
    }

    private static final class Ranges {
        private final long total;
        private final long[] starts = new long[BASE_STRIDES.length + 5];
        private final long[] ends = new long[starts.length];
        private int count;
        private long end = DATA_START;

        Ranges(long total) {
            this.total = total;
        }

        void add(long start, long size, String name) {
            if (start == 0 && size == 0) {
                return;
            }
            if (start < DATA_START || start > total || size > total - start) {
                throw invalid(name + " is out of bounds");
            }
            if (size == 0) {
                return;
            }
            long stop = start + size;
            for (int i = 0; i < count; i++) {
                if (start < ends[i] && starts[i] < stop) {
                    throw invalid(name + " overlaps another MCNT range");
                }
            }
            starts[count] = start;
            ends[count++] = stop;
            end = Math.max(end, stop);
        }
    }

    private static final class Pool {
        final byte[] raw;
        private final int start;
        private final int size;
        private final Map<Long, String> ids = new HashMap<Long, String>();
        private final Map<Long, String> text = new HashMap<Long, String>();
        private final Map<Long, String> mods = new HashMap<Long, String>();

        Pool(byte[] raw, int start, int size) {
            this.raw = raw;
            this.start = start;
            this.size = size;
        }

        private long span(int ref) {
            long offset = u32(raw, ref);
            long length = u32(raw, ref + 4);
            if (offset > size || length > size - offset) {
                throw invalid("string pool reference is out of bounds at byte " + ref);
            }
            int end = (int) (offset + length);
            if (length > 0 && end < size && (raw[start + end] & 0xc0) == 0x80) {
                throw invalid("string pool reference ends inside a UTF-8 sequence at byte " + ref);
            }
            return (offset << 32) | length;
        }

        String identifier(int ref, boolean sourceMod) {
            long span = span(ref);
            Map<Long, String> cache = sourceMod ? mods : ids;
            String found = cache.get(span);
            if (found != null) {
                return found;
            }
            int at = start + (int) (span >>> 32);
            int length = (int) span;
            int end = at + length;
            int i = at;
            while (i < end && namespaceByte(raw[i])) {
                i++;
            }
            boolean valid = i > at;
            if (!sourceMod) {
                valid = valid && i < end - 1 && raw[i] == ':';
                if (valid) {
                    i++;
                    while (i < end && (namespaceByte(raw[i]) || raw[i] == '/')) {
                        i++;
                    }
                }
            }
            if (!valid || i != end) {
                throw invalid("noncanonical " + (sourceMod ? "source mod ID" : "resource ID") + " at byte " + ref);
            }
            String value = new String(raw, at, length, StandardCharsets.US_ASCII);
            cache.put(span, value);
            return value;
        }

        String text(int ref) {
            long span = span(ref);
            String found = text.get(span);
            if (found != null) {
                return found;
            }
            try {
                String value = StandardCharsets.UTF_8.newDecoder().decode(
                    ByteBuffer.wrap(raw, start + (int) (span >>> 32), (int) span)).toString();
                text.put(span, value);
                return value;
            } catch (CharacterCodingException e) {
                throw invalid("invalid UTF-8 tab title at byte " + ref);
            }
        }
    }

    private static boolean namespaceByte(byte b) {
        return (b >= 'a' && b <= 'z') || (b >= '0' && b <= '9') || b == '_' || b == '.' || b == '-';
    }

    private static int directory(int index) {
        return DIR_START + index * ItemDef88.MCNT_DIR_ENTRY_BYTES;
    }

    private static int u16(byte[] raw, int at) {
        return (raw[at] & 255) | ((raw[at + 1] & 255) << 8);
    }

    private static long u32(byte[] raw, int at) {
        return Integer.toUnsignedLong(Xxh64.le32(raw, at));
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException("MCNT creative links: " + message);
    }
}
