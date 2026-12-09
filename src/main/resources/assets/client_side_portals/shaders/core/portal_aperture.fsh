#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D PortalColor;
layout(std140) uniform ApertureView {
    mat4 ClipFromLocal;
    vec4 TargetSize;
    mat4 PreviousClipFromLocal;
    vec4 PreviousWindow;
};
layout(location = 0) in vec4 currentClip;
layout(location = 1) in vec4 previousClip;
layout(location = 0) out vec4 fragColor;

void main() {
    vec2 uv = gl_FragCoord.xy / TargetSize.xy;
    if (TargetSize.z > 0.0) {
        uvec2 tile = uvec2(gl_FragCoord.xy / 9.0);
        uint h = tile.x * 0x1f123bb5u + tile.y * 0x5f356495u;
        h = (h ^ (h >> 16u)) * 0x7feb352du;
        h = (h ^ (h >> 15u)) * 0x846ca68bu;
        h ^= h >> 16u;
        if (float(h & 1023u) / 1024.0 < TargetSize.z) discard;
    }
    if (TargetSize.w > 0.5) {
        vec2 ndc = currentClip.xy / currentClip.w;
        vec2 oldNdc = previousClip.xy / max(previousClip.w, 0.0001);
        // Relative NDC displacement, keeping the host backend's pixel-center
        // and Y-origin convention. Clamp to pixels actually rendered last frame.
        float yAxis = dFdy(ndc.y) < 0.0 ? -1.0 : 1.0;
        uv = clamp(uv + 0.5 * (oldNdc - ndc) * vec2(1.0, yAxis),
                   PreviousWindow.xy, PreviousWindow.zw);
    }
    fragColor = texture(PortalColor, uv);
}
