#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D PortalColor;
uniform sampler2D VanillaFilm;
layout(std140) uniform ApertureView {
    mat4 ClipFromLocal;
    vec4 TargetSize;
    vec4 FilmRegion;
    vec4 FilmTiles;
    ivec4 ParentReference;
    ivec4 SourceReference;
};
layout(location = 0) in vec2 filmUv;
layout(location = 0) out vec4 fragColor;

void main() {
    // Smooth interpolation corrects for distance and foreshortening across the host quad.
    // Match the original nearest full-view sample's exact texel center; a cropped
    // parent and a pre-existing reduced-depth child carry independent reference extents.
    ivec2 parentTexel = ivec2(gl_FragCoord.xy) + ParentReference.zw;
    ivec2 sourceTexel = ((2 * parentTexel + ivec2(1)) * SourceReference.xy)
        / (2 * ParentReference.xy) - SourceReference.zw;
    // Parent portions beyond the proven source rectangle cannot sample edge color or write depth.
    if (any(lessThan(sourceTexel, ivec2(0))) || any(greaterThanEqual(sourceTexel, textureSize(PortalColor, 0)))) discard;
    if (TargetSize.z > 0.0) {
        uvec2 tile = uvec2(gl_FragCoord.xy / 9.0);
        uint h = tile.x * 0x1f123bb5u + tile.y * 0x5f356495u;
        h = (h ^ (h >> 16u)) * 0x7feb352du;
        h = (h ^ (h >> 15u)) * 0x846ca68bu;
        h ^= h >> 16u;
        if (float(h & 1023u) / 1024.0 < TargetSize.z) discard;
    }
    fragColor = texelFetch(PortalColor, sourceTexel, 0);
    if (TargetSize.w > 0.0) {
        vec2 inset = 0.5 / vec2(textureSize(VanillaFilm, 0));
        vec2 atlasUv = mix(FilmRegion.xy + inset, FilmRegion.zw - inset, fract(filmUv * FilmTiles.xy));
        vec4 film = textureLod(VanillaFilm, atlasUv, 0.0);
        fragColor.rgb = mix(fragColor.rgb, film.rgb, film.a * TargetSize.w);
    }
}
