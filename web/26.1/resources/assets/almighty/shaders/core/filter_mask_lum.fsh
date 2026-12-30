#version 330

uniform sampler2D Sampler0;

in vec2 texCoord0;
out vec4 fragColor;

void main() {

    vec4 tex = texture(Sampler0, texCoord0);
    fragColor = vec4(0.0, 0.0, 0.0, dot(tex.rgb, vec3(0.2126, 0.7152, 0.0722)));
}
