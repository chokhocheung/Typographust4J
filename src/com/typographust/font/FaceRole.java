package com.typographust.font;

/**
 * Role assigned to each uploaded face within the assembled family.
 */
public sealed interface FaceRole permits FaceRole.Default, FaceRole.Master, FaceRole.Excluded {
    String id();

    double weight();

    boolean italic();

    record Default(String id, double weight, boolean italic) implements FaceRole {}

    record Master(String id, double weight, boolean italic, int drawn, int total) implements FaceRole {}

    record Excluded(String id, double weight, boolean italic, String reason) implements FaceRole {}
}
