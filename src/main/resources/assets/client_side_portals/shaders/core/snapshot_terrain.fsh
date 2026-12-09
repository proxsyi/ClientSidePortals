#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:texture_sampling.glsl>

layout(std140) uniform PortalView {
    mat4 ClipFromSection;
    vec4 ExitPlane;
    vec4 EyeInSection;
    vec4 DestinationFog;
    vec4 FogDistances;
};
uniform sampler2D Sampler0;
layout(location = 0) in vec4 terrainColor;
layout(location = 1) in vec2 atlasUv;
layout(location = 2) in float exitDistance;
layout(location = 3) in vec2 fogDistance;
layout(location = 0) out vec4 fragColor;

float fogRamp(float d, vec2 limits) {
    return clamp((d - limits.x) / max(0.001, limits.y - limits.x), 0.0, 1.0);
}

void main() {
    // Match Minecraft's terrain sampling: keep texel centers sharp, but blend texel
    // coverage at edges. Raw nearest sampling made thin cutout plants shimmer as
    // their projected footprint moved, even with the native model winding intact.
    // Sample before the per-fragment clip so UV derivatives remain defined at the exit.
    vec4 texel = sampleNearest(Sampler0, atlasUv, 1.0 / vec2(textureSize(Sampler0, 0)));
    if (exitDistance < 0.0) discard;
#ifdef PORTAL_TRANSLUCENT
    if (texel.a <= 0.01) discard;
    fragColor = vec4(texel.rgb * terrainColor.rgb, texel.a * terrainColor.a);
#else
#ifdef PORTAL_CUTOUT
    if (texel.a < 0.5) discard;
#endif
    fragColor = vec4(texel.rgb * terrainColor.rgb, 1.0);
#endif
    float fog = max(fogRamp(fogDistance.x, FogDistances.xy), fogRamp(fogDistance.y, FogDistances.zw));
    fragColor.rgb = mix(fragColor.rgb, DestinationFog.rgb, fog);
}
