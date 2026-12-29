F=$HOME/venvs/majordome/lib/python3.14/site-packages/imageio_ffmpeg/binaries/ffmpeg-linux-x86_64-v9.0.2
cd $(dirname "$0")/shots
ls -la video
V=$(ls video/*.webm | head -1)
$F -hide_banner -i "$V" 2>&1 | grep Duration
$F -y -loglevel error -i "$V" -vf "setpts=PTS/3,fps=8,scale=960:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=128:stats_mode=diff[p];[b][p]paletteuse=dither=bayer:bayer_scale=4:diff_mode=rectangle" diagnose.gif && ls -la diagnose.gif
