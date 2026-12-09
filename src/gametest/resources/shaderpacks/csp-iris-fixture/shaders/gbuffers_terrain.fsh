#version 120

uniform sampler2D gtexture;
uniform sampler2D lightmap;
varying vec2 atlasUv;
varying vec2 lightUv;
varying vec4 vertexColor;

/* DRAWBUFFERS:0 */
void main() {
    vec4 surface = texture2D(gtexture, atlasUv) * vertexColor;
    if (surface.a < 0.1) discard;
    gl_FragData[0] = vec4(surface.rgb * texture2D(lightmap, lightUv).rgb, surface.a);
}
