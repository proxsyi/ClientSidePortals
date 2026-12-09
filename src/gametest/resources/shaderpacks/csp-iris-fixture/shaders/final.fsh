#version 330 compatibility
uniform sampler2D colortex0;
in vec2 screenUv;
layout(location = 0) out vec4 outColor;
void main() {
    vec3 original = texture(colortex0, screenUv).rgb;
    outColor = vec4(original * vec3(0.88, 0.94, 1.0), 1.0);
}
