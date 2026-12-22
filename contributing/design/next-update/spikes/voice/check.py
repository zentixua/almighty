"""What a player would hear: active speech time and left/right level of OpenAL Soft's recorded WAV."""
import subprocess, sys
import array
src, rate, wav = sys.argv[1], int(sys.argv[2]), sys.argv[3]
def pcm(args, ch):
    return array.array('h', subprocess.run(['ffmpeg', '-v', 'error', *args, '-ac', str(ch), '-ar', '16000', '-f', 's16le', '-'],
                                           stdout=subprocess.PIPE).stdout)
a = pcm(['-f', 's16le', '-ar', str(rate), '-ac', '1', '-i', src], 1)
b = pcm(['-i', wav], 2)
l, r = b[0::2], b[1::2]
def rms(x): return (sum(v * v for v in x) / max(1, len(x))) ** .5
def active(x, k=160):
    f = [rms(x[i:i + k]) for i in range(0, len(x), k)]; top = max(f)
    return sum(1 for v in f if v > top * .03) * k / 16000
m = [x if abs(x) > abs(y) else y for x, y in zip(l, r)]
print('source %.1f s, active speech %.1f s; heard %.1f s, active speech %.1f s; left/right level %.1f'
      % (len(a) / 16000, active(a), len(m) / 16000, active(m), rms(l) / max(1e-9, rms(r))))
