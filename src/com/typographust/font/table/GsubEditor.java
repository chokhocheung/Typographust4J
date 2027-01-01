package com.typographust.font.table;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.BinaryWriter;
import com.typographust.font.io.TableSource;
import com.typographust.font.io.TempStore;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Adds single-substitution features ({@code tnum}, {@code pnum}…) to an existing {@code GSUB}
 * table without disturbing existing lookups or requiring full subtable deserialization.
 * <p>
 * Keeps the original {@code GSUB} bytes verbatim at the tail of the new table (streamed via
 * {@link FileChannel#transferTo}), wraps every original lookup in a Type 7 Extension lookup
 * preserving lookup indices, and appends new Type 1 Format 2 lookups at the end.
 */
public final class GsubEditor {
    private static final String SCRIPT_DEFAULT = "DFLT";

    private GsubEditor() {}

    public record GlyphPair(int from, int to) {}

    public record SubstitutionFeature(String tag, List<GlyphPair> pairs) {}

    private record LangSys(int required, int[] features) {}

    private record LangSysEntry(String tag, LangSys sys) {}

    private record Script(String tag, LangSys defaultLangSys, List<LangSysEntry> langSys) {}

    private record Feature(String tag, byte[] params, int[] lookups) {}

    private record LookupRef(int type, int flag, Integer markFilteringSet, long[] subtables) {}

    private record Parsed(List<Script> scripts, List<Feature> features, List<LookupRef> lookups) {}

    /** Returns sorted feature tags present in {@code GSUB} (or {@code GPOS}). */
    public static List<String> featureTags(TableSource table) {
        if (table == null || table.length() < 10) return List.of();
        try {
            byte[] hdr = table.readSlice(0, 10);
            int featureListAt = new BinaryReader(hdr).seek(6).u16();
            if (featureListAt == 0 || featureListAt + 2 > table.length()) return List.of();
            int count = new BinaryReader(table.readSlice(featureListAt, 2)).u16();
            if (featureListAt + 2L + count * 6L > table.length()) return List.of();

            byte[] recs = table.readSlice(featureListAt + 2L, count * 6);
            BinaryReader r = new BinaryReader(recs);
            Set<String> tags = new TreeSet<>();
            for (int i = 0; i < count; i++) {
                tags.add(r.tag());
                r.u16();
            }
            return List.copyOf(tags);
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /**
     * Finds glyph IDs that Type 1 (SingleSubst) lookups under features matching {@code tagFilter}
     * substitute {@code fromGids} into (e.g. slashed zero, oldstyle figures, stylistic sets).
     */
    public static List<Integer> substitutesOf(
            TableSource gsub, Set<Integer> fromGids, Predicate<String> tagFilter) {
        if (gsub == null || gsub.length() < 10 || fromGids.isEmpty()) return List.of();
        try {
            Parsed parsed = parse(gsub);
            Set<Integer> lookupIndices = new HashSet<>();
            for (Feature f : parsed.features()) {
                if (tagFilter.test(f.tag())) {
                    for (int l : f.lookups()) lookupIndices.add(l);
                }
            }

            Set<Integer> out = new TreeSet<>();
            for (int index : lookupIndices) {
                if (index < 0 || index >= parsed.lookups().size()) continue;
                LookupRef lookup = parsed.lookups().get(index);
                if (lookup.type() != 1) continue;
                for (long at : lookup.subtables()) {
                    if (at + 6 > gsub.length()) continue;
                    BinaryReader sr = new BinaryReader(gsub.readSlice(at, 6));
                    int format = sr.u16();
                    int covOff = sr.u16();
                    int third = sr.u16();
                    List<Integer> coverage = readCoverage(gsub, at + covOff);
                    if (format == 1) {
                        int delta = (short) third;
                        for (int g : coverage) {
                            if (fromGids.contains(g)) out.add((g + delta) & 0xFFFF);
                        }
                    } else if (format == 2) {
                        int subCount = third;
                        if (at + 6L + subCount * 2L > gsub.length()) continue;
                        BinaryReader subR = new BinaryReader(gsub.readSlice(at + 6, subCount * 2));
                        int[] subs = new int[subCount];
                        for (int i = 0; i < subCount; i++) subs[i] = subR.u16();
                        for (int i = 0; i < Math.min(coverage.size(), subCount); i++) {
                            int g = coverage.get(i);
                            if (fromGids.contains(g)) out.add(subs[i]);
                        }
                    }
                }
            }
            out.removeAll(fromGids);
            return List.copyOf(out);
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /**
     * Reads single-substitution {@code [from -> to]} mappings for a specific feature tag
     * (used by the Swing {@code Numbers} preview to switch between native and generated figures).
     */
    public static Map<Integer, Integer> singleSubstitutionMap(TableSource gsub, String featureTag) {
        Map<Integer, Integer> map = new HashMap<>();
        if (gsub == null || gsub.length() < 10) return map;
        try {
            Parsed parsed = parse(gsub);
            Set<Integer> lookupIndices = new HashSet<>();
            for (Feature f : parsed.features()) {
                if (featureTag.equals(f.tag())) {
                    for (int l : f.lookups()) lookupIndices.add(l);
                }
            }
            for (int index : lookupIndices) {
                if (index < 0 || index >= parsed.lookups().size()) continue;
                LookupRef lookup = parsed.lookups().get(index);
                if (lookup.type() != 1) continue;
                for (long at : lookup.subtables()) {
                    if (at + 6 > gsub.length()) continue;
                    BinaryReader sr = new BinaryReader(gsub.readSlice(at, 6));
                    int format = sr.u16();
                    int covOff = sr.u16();
                    int third = sr.u16();
                    List<Integer> coverage = readCoverage(gsub, at + covOff);
                    if (format == 1) {
                        int delta = (short) third;
                        for (int g : coverage) map.putIfAbsent(g, (g + delta) & 0xFFFF);
                    } else if (format == 2) {
                        int subCount = third;
                        if (at + 6L + subCount * 2L > gsub.length()) continue;
                        BinaryReader subR = new BinaryReader(gsub.readSlice(at + 6, subCount * 2));
                        for (int i = 0; i < Math.min(coverage.size(), subCount); i++) {
                            map.putIfAbsent(coverage.get(i), subR.u16());
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return map;
    }

    /**
     * Streams a new {@code GSUB} table with {@code addedFeatures} appended, keeping the original
     * table bytes verbatim at the end via {@code FileChannel.transferTo}.
     */
    public static TableSource addSubstitutions(
            TableSource original,
            List<SubstitutionFeature> addedFeatures,
            Path outFile,
            TempStore tempStore) throws IOException {
        List<SubstitutionFeature> wanted = addedFeatures.stream()
                .filter(f -> f.pairs() != null && !f.pairs().isEmpty())
                .toList();
        boolean hasOrig = (original != null && original.length() >= 10);
        Parsed parsed = hasOrig ? parse(original) : new Parsed(List.of(), List.of(), List.of());

        int newLookupStart = parsed.lookups().size();

        record MergedFeature(String tag, byte[] params, int[] lookups, Integer oldIndex, int origPos) {}
        List<MergedFeature> merged = new ArrayList<>(parsed.features().size() + wanted.size());
        int pos = 0;
        for (int i = 0; i < parsed.features().size(); i++) {
            Feature f = parsed.features().get(i);
            merged.add(new MergedFeature(f.tag(), f.params(), f.lookups(), i, pos++));
        }
        for (int i = 0; i < wanted.size(); i++) {
            SubstitutionFeature sf = wanted.get(i);
            merged.add(new MergedFeature(sf.tag(), null, new int[]{newLookupStart + i}, null, pos++));
        }
        merged.sort(Comparator.comparing(MergedFeature::tag).thenComparingInt(MergedFeature::origPos));

        Map<Integer, Integer> remap = new HashMap<>();
        List<Integer> addedIndices = new ArrayList<>();
        for (int newIdx = 0; newIdx < merged.size(); newIdx++) {
            MergedFeature mf = merged.get(newIdx);
            if (mf.oldIndex() != null) remap.put(mf.oldIndex(), newIdx);
            else addedIndices.add(newIdx);
        }

        List<Script> scripts = new ArrayList<>(parsed.scripts().size() + 2);
        for (Script s : parsed.scripts()) {
            LangSys defSys = s.defaultLangSys() != null
                    ? fixLangSys(s.defaultLangSys(), remap, addedIndices)
                    : new LangSys(0xFFFF, toIntArray(addedIndices));
            List<LangSysEntry> langs = new ArrayList<>(s.langSys().size());
            for (LangSysEntry le : s.langSys()) {
                langs.add(new LangSysEntry(le.tag(), fixLangSys(le.sys(), remap, addedIndices)));
            }
            scripts.add(new Script(s.tag(), defSys, langs));
        }

        if (scripts.stream().noneMatch(s -> SCRIPT_DEFAULT.equals(s.tag()))) {
            Script donor = parsed.scripts().stream().filter(s -> "latn".equals(s.tag())).findFirst()
                    .orElse(parsed.scripts().isEmpty() ? null : parsed.scripts().getFirst());
            LangSys sys = (donor != null && donor.defaultLangSys() != null)
                    ? fixLangSys(donor.defaultLangSys(), remap, addedIndices)
                    : new LangSys(0xFFFF, toIntArray(addedIndices));
            scripts.add(new Script(SCRIPT_DEFAULT, sys, List.of()));
        }
        if (scripts.stream().noneMatch(s -> "latn".equals(s.tag())) && parsed.scripts().isEmpty()) {
            scripts.add(new Script("latn", new LangSys(0xFFFF, toIntArray(addedIndices)), List.of()));
        }
        scripts.sort(Comparator.comparing(Script::tag));

        // Write header, ScriptList, FeatureList, LookupList prefix
        BinaryWriter w = new BinaryWriter(4096);
        w.u16(1).u16(0); // version 1.0 (drops stale 1.1 FeatureVariations)
        int headerScript = w.length(); w.u16(0);
        int headerFeature = w.length(); w.u16(0);
        int headerLookup = w.length(); w.u16(0);

        // ScriptList
        int scriptListAt = w.length();
        w.patchU16(headerScript, offset16(0, scriptListAt));
        w.u16(scripts.size());
        int[] scriptRecAt = new int[scripts.size()];
        for (int i = 0; i < scripts.size(); i++) {
            w.tag(scripts.get(i).tag());
            scriptRecAt[i] = w.length();
            w.u16(0);
        }
        for (int i = 0; i < scripts.size(); i++) {
            Script s = scripts.get(i);
            int scriptAt = w.length();
            w.patchU16(scriptRecAt[i], offset16(scriptListAt, scriptAt));
            int defaultAt = w.length();
            w.u16(0);
            w.u16(s.langSys().size());
            int[] langRecAt = new int[s.langSys().size()];
            for (int k = 0; k < s.langSys().size(); k++) {
                w.tag(s.langSys().get(k).tag());
                langRecAt[k] = w.length();
                w.u16(0);
            }
            if (s.defaultLangSys() != null) {
                w.patchU16(defaultAt, offset16(scriptAt, w.length()));
                writeLangSys(w, s.defaultLangSys());
            }
            for (int k = 0; k < s.langSys().size(); k++) {
                w.patchU16(langRecAt[k], offset16(scriptAt, w.length()));
                writeLangSys(w, s.langSys().get(k).sys());
            }
        }

        // FeatureList
        int featureListAt = w.length();
        w.patchU16(headerFeature, offset16(0, featureListAt));
        w.u16(merged.size());
        int[] featureRecAt = new int[merged.size()];
        for (int i = 0; i < merged.size(); i++) {
            w.tag(merged.get(i).tag());
            featureRecAt[i] = w.length();
            w.u16(0);
        }
        for (int i = 0; i < merged.size(); i++) {
            MergedFeature f = merged.get(i);
            int featureAt = w.length();
            w.patchU16(featureRecAt[i], offset16(featureListAt, featureAt));
            int paramsAt = w.length();
            w.u16(0);
            w.u16(f.lookups().length);
            for (int l : f.lookups()) w.u16(l);
            if (f.params() != null) {
                w.patchU16(paramsAt, offset16(featureAt, w.length()));
                w.bytes(f.params());
            }
        }

        // LookupList
        int lookupListAt = w.length();
        w.patchU16(headerLookup, offset16(0, lookupListAt));
        int totalLookups = parsed.lookups().size() + wanted.size();
        w.u16(totalLookups);
        int[] lookupRecAt = new int[totalLookups];
        for (int i = 0; i < totalLookups; i++) {
            lookupRecAt[i] = w.length();
            w.u16(0);
        }

        record PendingExt(int at, long target) {}
        List<PendingExt> pendingExts = new ArrayList<>();

        for (int i = 0; i < parsed.lookups().size(); i++) {
            LookupRef l = parsed.lookups().get(i);
            int lookupAt = w.length();
            w.patchU16(lookupRecAt[i], offset16(lookupListAt, lookupAt));
            w.u16(7); // Extension Substitution
            w.u16(l.flag());
            w.u16(l.subtables().length);
            int[] subRecAt = new int[l.subtables().length];
            for (int k = 0; k < l.subtables().length; k++) {
                subRecAt[k] = w.length();
                w.u16(0);
            }
            if (l.markFilteringSet() != null) w.u16(l.markFilteringSet());
            for (int k = 0; k < l.subtables().length; k++) {
                int extAt = w.length();
                w.patchU16(subRecAt[k], offset16(lookupAt, extAt));
                w.u16(1); // format 1
                w.u16(l.type());
                pendingExts.add(new PendingExt(w.length(), l.subtables()[k]));
                w.u32(0);
            }
        }

        for (int i = 0; i < wanted.size(); i++) {
            SubstitutionFeature sf = wanted.get(i);
            int lookupAt = w.length();
            w.patchU16(lookupRecAt[newLookupStart + i], offset16(lookupListAt, lookupAt));
            w.u16(1); // Single Substitution
            w.u16(0); // lookupFlag
            w.u16(1); // subTableCount
            int subRecAt = w.length();
            w.u16(0);

            List<GlyphPair> pairs = new ArrayList<>(sf.pairs());
            pairs.sort(Comparator.comparingInt(GlyphPair::from));
            int subAt = w.length();
            w.patchU16(subRecAt, offset16(lookupAt, subAt));
            w.u16(2); // format 2: explicit substitutes
            int covRecAt = w.length();
            w.u16(0);
            w.u16(pairs.size());
            for (GlyphPair p : pairs) w.u16(p.to());
            w.patchU16(covRecAt, offset16(subAt, w.length()));
            w.u16(1); // coverage format 1
            w.u16(pairs.size());
            for (GlyphPair p : pairs) w.u16(p.from());
        }

        if (hasOrig) {
            w.pad(4);
            long originalAt = w.length();
            for (PendingExt ext : pendingExts) {
                // Offset32 from start of ExtensionSubst subtable (ext.at - 4)
                w.patchU32(ext.at(), originalAt + ext.target() - (ext.at() - 4L));
            }
            try (FileChannel out = FileChannel.open(
                    outFile,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                ByteBuffer prefixBuf = ByteBuffer.wrap(w.buffer(), 0, w.length());
                while (prefixBuf.hasRemaining()) out.write(prefixBuf);
                original.transferTo(0, original.length(), out);
            }
            long totalLen = originalAt + original.length();
            return new TableSource.FileSlice(tempStore.openRead(outFile), 0, totalLen);
        }

        return new TableSource.MemoryBytes(w.toBytes());
    }

    private static void writeLangSys(BinaryWriter w, LangSys sys) {
        w.u16(0); // lookupOrderOffset (reserved)
        w.u16(sys.required());
        w.u16(sys.features().length);
        for (int idx : sys.features()) w.u16(idx);
    }

    private static LangSys fixLangSys(LangSys sys, Map<Integer, Integer> remap, List<Integer> added) {
        int req = (sys.required() == 0xFFFF) ? 0xFFFF : remap.getOrDefault(sys.required(), 0xFFFF);
        Set<Integer> set = new TreeSet<>();
        for (int oldIdx : sys.features()) {
            Integer ni = remap.get(oldIdx);
            if (ni != null) set.add(ni);
        }
        set.addAll(added);
        return new LangSys(req, toIntArray(set));
    }

    private static int[] toIntArray(java.util.Collection<Integer> c) {
        int[] out = new int[c.size()];
        int i = 0;
        for (int v : c) out[i++] = v;
        return out;
    }

    private static int offset16(int from, int to) throws IOException {
        int d = to - from;
        if (d < 0 || d > 0xFFFF) {
            throw new IOException("GSUB grew past the 64 KB a 16-bit offset can reach.");
        }
        return d;
    }

    private static Parsed parse(TableSource table) throws IOException {
        BinaryReader h = new BinaryReader(table.readSlice(0, 10));
        h.skip(4); // version
        int scriptListAt = h.u16();
        int featureListAt = h.u16();
        int lookupListAt = h.u16();

        List<Script> scripts = new ArrayList<>();
        if (scriptListAt != 0 && scriptListAt + 2 <= table.length()) {
            int count = new BinaryReader(table.readSlice(scriptListAt, 2)).u16();
            BinaryReader r = new BinaryReader(table.readSlice(scriptListAt + 2L, count * 6));
            for (int i = 0; i < count; i++) {
                String tag = r.tag();
                long scriptAt = scriptListAt + r.u16();
                BinaryReader sr = new BinaryReader(table.readSlice(scriptAt, 4));
                int defOff = sr.u16();
                int langCount = sr.u16();
                List<LangSysEntry> langSys = new ArrayList<>(langCount);
                if (langCount > 0) {
                    BinaryReader lr = new BinaryReader(table.readSlice(scriptAt + 4, langCount * 6));
                    for (int k = 0; k < langCount; k++) {
                        String lTag = lr.tag();
                        langSys.add(new LangSysEntry(lTag, readLangSys(table, scriptAt + lr.u16())));
                    }
                }
                LangSys defSys = defOff != 0 ? readLangSys(table, scriptAt + defOff) : null;
                scripts.add(new Script(tag, defSys, langSys));
            }
        }

        List<Feature> features = new ArrayList<>();
        if (featureListAt != 0 && featureListAt + 2 <= table.length()) {
            int count = new BinaryReader(table.readSlice(featureListAt, 2)).u16();
            BinaryReader r = new BinaryReader(table.readSlice(featureListAt + 2L, count * 6));
            for (int i = 0; i < count; i++) {
                String tag = r.tag();
                long featureAt = featureListAt + r.u16();
                BinaryReader fr = new BinaryReader(table.readSlice(featureAt, 4));
                int paramsOff = fr.u16();
                int lookupCount = fr.u16();
                int[] lookups = new int[lookupCount];
                if (lookupCount > 0) {
                    BinaryReader lr = new BinaryReader(table.readSlice(featureAt + 4, lookupCount * 2));
                    for (int k = 0; k < lookupCount; k++) lookups[k] = lr.u16();
                }
                byte[] params = readParams(table, featureAt, featureListAt, tag, paramsOff);
                features.add(new Feature(tag, params, lookups));
            }
        }

        List<LookupRef> lookups = new ArrayList<>();
        if (lookupListAt != 0 && lookupListAt + 2 <= table.length()) {
            int count = new BinaryReader(table.readSlice(lookupListAt, 2)).u16();
            BinaryReader r = new BinaryReader(table.readSlice(lookupListAt + 2L, count * 2));
            for (int i = 0; i < count; i++) {
                long lookupAt = lookupListAt + r.u16();
                BinaryReader lr = new BinaryReader(table.readSlice(lookupAt, 6));
                int type = lr.u16();
                int flag = lr.u16();
                int n = lr.u16();
                long[] subtables = new long[n];
                long cur = lookupAt + 6;
                if (n > 0) {
                    BinaryReader sr = new BinaryReader(table.readSlice(cur, n * 2));
                    for (int k = 0; k < n; k++) subtables[k] = lookupAt + sr.u16();
                    cur += n * 2L;
                }
                Integer markFilteringSet = (flag & 0x10) != 0
                        ? new BinaryReader(table.readSlice(cur, 2)).u16()
                        : null;

                // Unwrap existing Type 7 Extension lookups to their real subtable positions
                if (type == 7) {
                    int realType = 0;
                    long[] unwrapped = new long[subtables.length];
                    for (int k = 0; k < subtables.length; k++) {
                        long extAt = subtables[k];
                        BinaryReader er = new BinaryReader(table.readSlice(extAt, 8));
                        er.u16(); // format
                        realType = er.u16();
                        unwrapped[k] = extAt + er.u32();
                    }
                    type = realType;
                    subtables = unwrapped;
                }
                lookups.add(new LookupRef(type, flag, markFilteringSet, subtables));
            }
        }
        return new Parsed(scripts, features, lookups);
    }

    private static LangSys readLangSys(TableSource table, long at) throws IOException {
        BinaryReader r = new BinaryReader(table.readSlice(at, 6));
        r.u16(); // lookupOrderOffset
        int req = r.u16();
        int count = r.u16();
        int[] feats = new int[count];
        if (count > 0) {
            BinaryReader fr = new BinaryReader(table.readSlice(at + 6, count * 2));
            for (int i = 0; i < count; i++) feats[i] = fr.u16();
        }
        return new LangSys(req, feats);
    }

    private static byte[] readParams(TableSource table, long featureAt, long featureListAt, String tag, int offset)
            throws IOException {
        if (offset == 0) return null;
        if ("size".equals(tag)) {
            for (long base : new long[]{featureAt, featureListAt}) {
                long at = base + offset;
                if (at + 10 > table.length()) continue;
                byte[] b = table.readSlice(at, 10);
                if (new BinaryReader(b).u16() > 0) return b;
            }
            return null;
        }
        long at = featureAt + offset;
        if (tag.matches("^ss\\d\\d$")) {
            return at + 4 <= table.length() ? table.readSlice(at, 4) : null;
        }
        if (tag.matches("^cv\\d\\d$")) {
            if (at + 14 > table.length()) return null;
            int charCount = new BinaryReader(table.readSlice(at + 12, 2)).u16();
            int len = 14 + charCount * 3;
            return at + len <= table.length() ? table.readSlice(at, len) : null;
        }
        return null;
    }

    private static List<Integer> readCoverage(TableSource table, long at) throws IOException {
        BinaryReader hr = new BinaryReader(table.readSlice(at, 4));
        int format = hr.u16();
        int count = hr.u16();
        List<Integer> out = new ArrayList<>(Math.max(16, count));
        if (format == 1) {
            BinaryReader r = new BinaryReader(table.readSlice(at + 4, count * 2));
            for (int i = 0; i < count; i++) out.add(r.u16());
        } else if (format == 2) {
            BinaryReader r = new BinaryReader(table.readSlice(at + 4, count * 6));
            for (int i = 0; i < count; i++) {
                int start = r.u16();
                int end = r.u16();
                r.u16(); // startCoverageIndex
                for (int g = start; g <= end; g++) out.add(g);
            }
        }
        return out;
    }
}
