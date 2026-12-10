#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D BoatTexture;
layout(std140) uniform BoatView {
    mat4 Clip;
    vec4 HiddenPlane;
    ivec4 PackedLightUv;
    vec4 Eye;
    vec4 DestinationFog;
    vec4 FogDistances;
};
layout(location = 0) in vec2 textureUv;
layout(location = 1) in float exitDistance;
layout(location = 2) in vec3 vertexLight;
layout(location = 3) in vec2 fogDistance;
layout(location = 0) out vec4 fragColor;

float fogRamp(float d, vec2 limits) {
    return clamp((d - limits.x) / max(0.001, limits.y - limits.x), 0.0, 1.0);
}

void main() {
    if (exitDistance < 0.0) discard;
    vec4 texel = texture(BoatTexture, textureUv);
    if (texel.a < 0.5) discard;
    vec3 color = texel.rgb * vertexLight;
    if (PackedLightUv.z != 0) {
        float fog = max(fogRamp(fogDistance.x, FogDistances.xy), fogRamp(fogDistance.y, FogDistances.zw));
        color = mix(color, DestinationFog.rgb, fog);
    }
    fragColor = vec4(color, 1.0);
}
