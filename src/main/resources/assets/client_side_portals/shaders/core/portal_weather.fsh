#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform WeatherView {
    mat4 ClipFromEye;
    vec4 ExitPlane;
    vec4 DestinationFog;
    vec4 FogDistances;
};
uniform sampler2D Sampler0;
layout(location = 0) in vec2 weatherUv;
layout(location = 1) in vec4 litWeather;
layout(location = 2) in float exitDistance;
layout(location = 3) in vec2 fogDistance;
layout(location = 0) out vec4 fragColor;

float fogRamp(float distance, vec2 limits) {
    return clamp((distance - limits.x) / max(0.001, limits.y - limits.x), 0.0, 1.0);
}

void main() {
    vec4 particle = texture(Sampler0, weatherUv) * litWeather;
    if (exitDistance < 0.0 || particle.a < 0.1) discard;
    float fog = max(fogRamp(fogDistance.x, FogDistances.xy), fogRamp(fogDistance.y, FogDistances.zw));
    fragColor = vec4(mix(particle.rgb, DestinationFog.rgb, fog), particle.a);
}
