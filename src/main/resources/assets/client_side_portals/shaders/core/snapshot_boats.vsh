#version 330
#extension GL_ARB_separate_shader_objects : require
#include <minecraft:light.glsl>
#include <minecraft:sample_lightmap.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec3 Normal;
layout(std140) uniform BoatView {
    mat4 Clip;
    vec4 HiddenPlane;
    ivec4 PackedLightUv;
    vec4 Eye;
    vec4 DestinationFog;
    vec4 FogDistances;
};
uniform sampler2D BoatLightmap;

layout(location = 0) out vec2 textureUv;
layout(location = 1) out float exitDistance;
layout(location = 2) out vec3 vertexLight;
layout(location = 3) out vec2 fogDistance;

void main() {
    vec4 position = vec4(Position, 1.0);
    gl_Position = Clip * position;
    textureUv = UV0;
    exitDistance = dot(HiddenPlane, position);
    vec3 relative = Position - Eye.xyz;
    fogDistance = vec2(length(relative), max(length(relative.xz), abs(relative.y)));
    vertexLight = minecraft_mix_light(Light0_Direction, Light1_Direction, normalize(Normal), vec4(1.0)).rgb
        * sample_lightmap(BoatLightmap, PackedLightUv.xy).rgb;
}
