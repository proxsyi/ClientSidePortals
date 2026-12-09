#version 330 compatibility
uniform sampler2D colortex0;
in vec2 screenUv;
layout(location = 0) out vec4 outColor;
void main() {
    vec3 original = texture(colortex0, screenUv).rgb;
    // A known color at the far left proves the final program actually ran.
    vec3 resolved = screenUv.x < 0.015 ? vec3(0.91, 0.05, 0.91) : original * vec3(0.88, 0.94, 1.0);
    outColor = vec4(resolved, 1.0);
}
