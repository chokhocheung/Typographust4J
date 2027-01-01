package com.typographust.font.table;

import com.typographust.font.io.BinaryWriter;
import com.typographust.font.synthesis.AxisModels;
import java.util.List;

/**
 * Builds OpenType {@code fvar} (v1.0) and {@code STAT} (v1.2, format-1 axis value records).
 */
public final class FvarStatBuilder {
    private static final int HIDDEN_AXIS_FLAG = 0x0001;
    private static final int ELIDABLE_AXIS_VALUE_NAME = 0x0002;

    private FvarStatBuilder() {}

    public record InstanceEntry(int subfamilyNameID, int postScriptNameID, double[] coords) {}

    public record AxisValueEntry(int axisIndex, double value, int nameID, boolean elidable) {}

    public static byte[] buildFvar(
            List<AxisModels.AxisDef> axes, int[] axisNameIDs, List<InstanceEntry> instances) {
        int axisCount = axes.size();
        int instanceSize = axisCount * 4 + 6; // + subfamilyNameID(2) + flags(2) + postScriptNameID(2)

        BinaryWriter w = new BinaryWriter(16 + axisCount * 20 + instances.size() * instanceSize + 4);
        w.u16(1); // majorVersion
        w.u16(0); // minorVersion
        w.u16(16); // axesArrayOffset
        w.u16(2); // reserved
        w.u16(axisCount);
        w.u16(20); // axisSize
        w.u16(instances.size());
        w.u16(instanceSize);

        for (int i = 0; i < axisCount; i++) {
            AxisModels.AxisDef axis = axes.get(i);
            w.tag(axis.tag());
            w.fixed(axis.min());
            w.fixed(axis.def());
            w.fixed(axis.max());
            w.u16(axis.hidden() ? HIDDEN_AXIS_FLAG : 0);
            w.u16(axisNameIDs[i]);
        }

        for (InstanceEntry inst : instances) {
            w.u16(inst.subfamilyNameID());
            w.u16(0); // flags
            for (double c : inst.coords()) w.fixed(c);
            w.u16(inst.postScriptNameID());
        }

        w.pad(4);
        return w.toBytes();
    }

    /**
     * {@code STAT} is required whenever {@code fvar} exists. All emitted axis values use format 1 (12 bytes).
     */
    public static byte[] buildStat(
            List<AxisModels.AxisDef> axes,
            int[] axisNameIDs,
            List<AxisValueEntry> values,
            int elidedFallbackNameID) {
        int axisCount = axes.size();
        int designAxesOffset = 20;
        int axisValueOffsetsPos = designAxesOffset + axisCount * 8;
        int valuesStart = axisValueOffsetsPos + values.size() * 2;

        BinaryWriter w = new BinaryWriter(valuesStart + values.size() * 12 + 4);
        w.u16(1); // majorVersion
        w.u16(2); // minorVersion
        w.u16(8); // designAxisSize
        w.u16(axisCount);
        w.u32(designAxesOffset);
        w.u16(values.size());
        w.u32(values.isEmpty() ? 0 : axisValueOffsetsPos);
        w.u16(elidedFallbackNameID);

        for (int i = 0; i < axisCount; i++) {
            w.tag(axes.get(i).tag());
            w.u16(axisNameIDs[i]);
            w.u16(i); // axisOrdering
        }

        int entrySize = 12;
        for (int i = 0; i < values.size(); i++) {
            w.u16(valuesStart - axisValueOffsetsPos + i * entrySize);
        }

        for (AxisValueEntry v : values) {
            w.u16(1); // format 1
            w.u16(v.axisIndex());
            w.u16(v.elidable() ? ELIDABLE_AXIS_VALUE_NAME : 0);
            w.u16(v.nameID());
            w.fixed(v.value());
        }

        w.pad(4);
        return w.toBytes();
    }
}
