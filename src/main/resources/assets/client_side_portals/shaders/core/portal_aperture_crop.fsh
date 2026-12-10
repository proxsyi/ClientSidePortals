#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D PortalColor;
uniform sampler2D VanillaFilm;
layout(std140) uniform ApertureView {
    mat4 ClipFromLocal;
    vec4 TargetSize;
    vec4 FilmRegion;
    vec4 FilmTiles;
    vec4 CropToSource;
};
layout(location = 0) in vec2 filmUv;
layout(location = 0) out vec4 fragColor;

void main() {
    // Smooth interpolation corrects for distance and foreshortening across the host quad.
    vec2 uv = gl_FragCoord.xy * CropToSource.xy + CropToSource.zw;
    // Parent portions beyond the proven source rectangle cannot sample edge color or write depth.
    if (any(lessThan(uv, vec2(0))) || any(greaterThanEqual(uv, vec2(1)))) discard;
    if (TargetSize.z > 0.0) {
        uvec2 tile = uvec2(gl_FragCoord.xy / 9.0);
        uint h = tile.x * 0x1f123bb5u + tile.y * 0x5f356495u;
        h = (h ^ (h >> 16u)) * 0x7feb352du;
        h = (h ^ (h >> 15u)) * 0x846ca68bu;
        h ^= h >> 16u;
        if (float(h & 1023u) / 1024.0 < TargetSize.z) discard;
    }
    fragColor = texture(PortalColor, uv);
    if (TargetSize.w > 0.0) {
        vec2 inset = 0.5 / vec2(textureSize(VanillaFilm, 0));
        vec2 atlasUv = mix(FilmRegion.xy + inset, FilmRegion.zw - inset, fract(filmUv * FilmTiles.xy));
        vec4 film = textureLod(VanillaFilm, atlasUv, 0.0);
        fragColor.rgb = mix(fragColor.rgb, film.rgb, film.a * TargetSize.w);
    }
}
