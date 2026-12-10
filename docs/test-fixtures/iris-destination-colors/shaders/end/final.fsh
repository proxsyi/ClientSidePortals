#version 120
uniform sampler2D colortex0;
varying vec2 uv;
void main() {
    vec3 scene = texture2D(colortex0, uv).rgb;
    float light = clamp(dot(scene, vec3(0.2126, 0.7152, 0.0722)), 0.0, 1.0);
    // Keep destination geometry visible; channel dominance identifies the program family.
    gl_FragColor = vec4(vec3(0.12, 0.12, 1.00) * (0.24 + 0.68 * light), 1.0);
}
