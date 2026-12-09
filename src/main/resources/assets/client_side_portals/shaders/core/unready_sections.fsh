#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) out vec4 fragColor;

void main() {
    // Deliberately not scenery: a neutral, nonanimated loading area, constrained by native depth.
    fragColor = vec4(0.052, 0.055, 0.060, 1.0);
}
