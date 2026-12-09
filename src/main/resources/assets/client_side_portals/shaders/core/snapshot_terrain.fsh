#version 330
#extension GL_ARB_separate_shader_objects : require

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
layout(location = 3) in vec3 eyeRelative;
layout(location = 0) out vec4 fragColor;

float fogRamp(float d, vec2 limits) {
    return clamp((d - limits.x) / max(0.001, limits.y - limits.x), 0.0, 1.0);
}

void main() {
    if (exitDistance < 0.0) discard;
    vec4 texel = texture(Sampler0, atlasUv);
#ifdef PORTAL_TRANSLUCENT
    if (texel.a <= 0.01) discard;
    fragColor = vec4(texel.rgb * terrainColor.rgb, texel.a * terrainColor.a);
#else
    if (texel.a < 0.5) discard;
    fragColor = vec4(texel.rgb * terrainColor.rgb, 1.0);
#endif
    float sphere = length(eyeRelative);
    float cylinder = max(length(eyeRelative.xz), abs(eyeRelative.y));
    float fog = max(fogRamp(sphere, FogDistances.xy), fogRamp(cylinder, FogDistances.zw));
    fragColor.rgb = mix(fragColor.rgb, DestinationFog.rgb, fog);
}
