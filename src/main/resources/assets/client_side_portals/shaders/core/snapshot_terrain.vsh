#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV2;

layout(std140) uniform PortalView {
    mat4 ClipFromSection;
    vec4 ExitPlane;
    vec4 EyeInSection;
    vec4 DestinationFog;
    vec4 FogDistances;
};
uniform sampler2D Sampler2;

layout(location = 0) out vec4 terrainColor;
layout(location = 1) out vec2 atlasUv;
layout(location = 2) out float exitDistance;
layout(location = 3) out vec2 fogDistance;

void main() {
    vec4 point = vec4(Position, 1.0);
    gl_Position = ClipFromSection * point;
    vec2 lightUv = (vec2(UV2) + vec2(8.0)) / 256.0;
    terrainColor = Color * texture(Sampler2, clamp(lightUv, vec2(0.03125), vec2(0.96875)));
    atlasUv = UV0;
    // Match vanilla terrain: interpolate the per-vertex distance, not the position.
    vec3 eyeRelative = Position - EyeInSection.xyz;
    fogDistance = vec2(length(eyeRelative), max(length(eyeRelative.xz), abs(eyeRelative.y)));
    exitDistance = dot(ExitPlane, point);
}
