"""Small synthetic media for subtitle/audio export regressions; requires imageio-ffmpeg."""
from pathlib import Path
import subprocess
import imageio_ffmpeg

root = Path(__file__).resolve().parents[1] / "app/src/androidTest/assets/download/subtitle-audio"
root.mkdir(parents=True, exist_ok=True)
ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()

def run(name, args):
    subprocess.run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", *args, str(root / name)], check=True)

video = ["-f", "lavfi", "-i", "testsrc2=size=160x90:rate=10"]
audio = ["-f", "lavfi", "-i", "sine=frequency=660:sample_rate=48000"]
run("aac.mp4", video + audio + ["-t", "2", "-map", "0:v", "-map", "1:a", "-c:v", "libx264", "-profile:v", "baseline", "-bf", "0", "-c:a", "aac", "-b:a", "64k"])
run("silent.mp4", video + ["-t", "2", "-an", "-c:v", "libx264", "-profile:v", "baseline", "-bf", "0"])
run("original.mp3", audio + ["-t", "2", "-vn", "-c:a", "libmp3lame", "-b:a", "64k"])
for codec, name in [("libopus", "opus.webm"), ("libvorbis", "vorbis.webm")]:
    run(name, video + audio + ["-t", "2", "-map", "0:v", "-map", "1:a", "-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8", "-c:a", codec])
captions = root / "fragmented.srt"
captions.write_text("1\n00:00:00,250 --> 00:00:01,500\nFragmented caption\n", encoding="utf-8")
try:
    run("fragmented.mp4", ["-i", str(captions), "-c:s", "mov_text", "-movflags", "empty_moov+default_base_moof+frag_keyframe"])
finally:
    captions.unlink()
print("Generated", root)
