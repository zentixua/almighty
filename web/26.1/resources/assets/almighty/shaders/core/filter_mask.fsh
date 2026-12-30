#version 330

uniform sampler2D Sampler0;

in vec2 texCoord0;
out vec4 fragColor;

void main() {

    fragColor = vec4(0.0, 0.0, 0.0, texture(Sampler0, texCoord0).a);
}
