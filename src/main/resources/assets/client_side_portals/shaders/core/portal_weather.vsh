#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:sample_lightmap.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
layout(location = 3) in ivec2 UV2;

layout(std140) uniform WeatherView {
    mat4 ClipFromEye;
    vec4 ExitPlane;
    vec4 DestinationFog;
    vec4 FogDistances;
};
uniform sampler2D Sampler2;

layout(location = 0) out vec2 weatherUv;
layout(location = 1) out vec4 litWeather;
layout(location = 2) out float exitDistance;
layout(location = 3) out vec2 fogDistance;

void main() {
    vec4 relative = vec4(Position, 1);
    gl_Position = ClipFromEye * relative;
    weatherUv = UV0;
    litWeather = Color * sample_lightmap(Sampler2, UV2);
    exitDistance = dot(ExitPlane, relative);
    fogDistance = vec2(length(Position), max(length(Position.xz), abs(Position.y)));
}
