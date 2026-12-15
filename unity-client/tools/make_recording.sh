#!/bin/bash
# Учебная «запись выступления» длительностью 180 с: на кадре крупно выведено время
# от начала записи, раз в секунду вспыхивает метка и звучит щелчок. По ним на
# нескольких устройствах видно и слышно, совпадает ли момент показа у разных зрителей.
# Запуск: tools/make_recording.sh <каталог видео> <каталог звука>
set -e
VIDEO_DIR=${1:-Assets/StreamingAssets}
AUDIO_DIR=${2:-Assets/Resources/Audio}
FONT=$(fc-match -f '%{file}' "DejaVu Sans:bold")
mkdir -p "$VIDEO_DIR" "$AUDIO_DIR"
# мелодия: восемь нот по полсекунды по кругу + щелчок в начале каждой секунды
AUDIO="0.25*sin(2*PI*t*220*pow(2,(2*mod(floor(t*2),8)+if(gte(mod(floor(t*2),8),3),-1,0))/12))*exp(-3*mod(t,0.5))+0.6*lt(mod(t,1),0.012)*sin(2*PI*t*1800)"
ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i "color=c=0x1b1640:s=1280x720:r=30:d=180" \
  -f lavfi -i "aevalsrc='${AUDIO}':s=44100:d=180" \
  -vf "\
drawbox=x=1180:y=40:w=60:h=60:color=0xffd54a:t=fill:enable='lt(mod(t,1),0.12)',\
drawtext=fontfile=${FONT}:text='Учебная запись выступления':fontcolor=white:fontsize=40:x=(w-tw)/2:y=80,\
drawtext=fontfile=${FONT}:text='%{eif\:floor(t/60)\:d\:2}\:%{eif\:mod(floor(t),60)\:d\:2}.%{eif\:mod(floor(t*10),10)\:d}':fontcolor=white:fontsize=220:x=(w-tw)/2:y=(h-th)/2,\
drawtext=fontfile=${FONT}:text='сгенерирована программно для проверки синхронного показа':fontcolor=0xb8bce0:fontsize=26:x=(w-tw)/2:y=600" \
  -c:v libx264 -profile:v baseline -pix_fmt yuv420p -preset veryfast -crf 30 -g 30 \
  -c:a aac -b:a 96k -movflags +faststart "$VIDEO_DIR/performance.mp4"
ffmpeg -hide_banner -loglevel error -y -i "$VIDEO_DIR/performance.mp4" -vn -c:a libvorbis -q:a 3 "$AUDIO_DIR/performance_audio.ogg"
ls -la "$VIDEO_DIR/performance.mp4" "$AUDIO_DIR/performance_audio.ogg"
