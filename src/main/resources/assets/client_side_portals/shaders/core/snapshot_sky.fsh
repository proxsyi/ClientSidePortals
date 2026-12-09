#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform SkyView {
    mat4 WorldFromClip;
    vec4 SkyColor;
    vec4 FogColor;
    vec4 SkyStyle;
};
uniform sampler2D EndSky;
layout(location = 0) in vec2 ndc;
layout(location = 0) out vec4 fragColor;

void main() {
    vec4 farPoint = WorldFromClip * vec4(ndc, 0.01, 1.0);
    vec3 ray = normalize(farPoint.xyz / farPoint.w);
    if (SkyStyle.x > 0.5) {
        vec3 magnitude = abs(ray);
        vec2 face;
        float scale;
        if (magnitude.x >= max(magnitude.y, magnitude.z)) {
            face = vec2(ray.y * sign(ray.x), ray.z);
            scale = magnitude.x;
        } else if (magnitude.y >= magnitude.z) {
            face = vec2(ray.x, -ray.z * sign(ray.y));
            scale = magnitude.y;
        } else {
            face = vec2(ray.x, ray.y * sign(ray.z));
            scale = magnitude.z;
        }
        // Each face uses the native bottom quad's X/Z UVs after Minecraft's cube-face rotation.
        // The End sky tiles the same texture sixteen times per face.
        vec2 endUv = fract((face / max(scale, 0.001) + 1.0) * 8.0);
        fragColor = vec4(texture(EndSky, endUv).rgb * (40.0 / 255.0), 1.0);
    } else {
        float aboveHorizon = smoothstep(-0.08, 0.35, ray.y);
        fragColor = vec4(mix(FogColor.rgb, SkyColor.rgb, aboveHorizon), 1.0);
    }
}
