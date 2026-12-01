#!/usr/bin/env bash
# Helpers for driving the test emulator (never the personal phone).
# Usage: . tools/emu.sh ; shot name ; tap x y ; text "abc" ; key BACK ; open URL
E=emulator-5554
SHOTS=/tmp/shots
mkdir -p "$SHOTS"
shot() { adb -s $E exec-out screencap -p > "$SHOTS/$1.png"; }
tap() { adb -s $E shell input tap "$1" "$2"; }
longtap() { adb -s $E shell input swipe "$1" "$2" "$1" "$2" "${3:-800}"; }
text() { adb -s $E shell input text "$1"; }
key() { adb -s $E shell input keyevent "KEYCODE_$1"; }
open() { adb -s $E shell am start -a android.intent.action.VIEW -d "$1" app.veil >/dev/null 2>&1; }
log() { adb -s $E logcat -d -v brief | grep -E "$1"; }
# Dump the UI tree; prints class, text, desc, bounds for app.veil nodes.
ui() {
  MSYS_NO_PATHCONV=1 adb -s $E shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 adb -s $E shell cat /sdcard/ui.xml | python -I -c "
import sys,re
sys.stdin.reconfigure(encoding='utf-8'); sys.stdout.reconfigure(encoding='utf-8'); x=sys.stdin.read()
for m in re.finditer(r'<node [^>]*>', x):
  n=m.group(0)
  g=lambda k: (re.search(k+r'=\"([^\"]*)\"',n) or [None,''])[1]
  if (g('text') or g('content-desc')) and g('package')=='app.veil':
    print(g('class').split('.')[-1], repr(g('text'))[:40], repr(g('content-desc'))[:24], g('bounds'))
"
}
# Tap the centre of the first node whose text or desc matches $1.
tapx() {
  MSYS_NO_PATHCONV=1 adb -s $E shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  local c
  c=$(MSYS_NO_PATHCONV=1 adb -s $E shell cat /sdcard/ui.xml | python -I -c "
import sys,re
sys.stdin.reconfigure(encoding='utf-8'); x=sys.stdin.read(); key=sys.argv[1]
for m in re.finditer(r'<node [^>]*>', x):
  n=m.group(0)
  g=lambda k: (re.search(k+r'=\"([^\"]*)\"',n) or [None,''])[1]
  if key in (g('text'), g('content-desc')):
    a=list(map(int,re.findall(r'\d+',g('bounds')))); print((a[0]+a[2])//2, (a[1]+a[3])//2); break
" "$1")
  [ -n "$c" ] && adb -s $E shell input tap $c || echo "not found: $1"
}
# Tap the Nth (1-based) EditText currently on screen.
tapfield() {
  MSYS_NO_PATHCONV=1 adb -s $E shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  local c
  c=$(MSYS_NO_PATHCONV=1 adb -s $E shell cat /sdcard/ui.xml | python -I -c "
import sys,re
sys.stdin.reconfigure(encoding='utf-8'); x=sys.stdin.read(); k=int(sys.argv[1]); i=0
for m in re.finditer(r'<node [^>]*>', x):
  n=m.group(0)
  if 'class=\"android.widget.EditText\"' in n:
    i+=1
    if i==k:
      a=list(map(int,re.findall(r'\d+',re.search(r'bounds=\"([^\"]*)\"',n).group(1)))); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
" "$1")
  [ -n "$c" ] && adb -s $E shell input tap $c || echo "no field $1"
}
# Print all text on screen from the web page (first N lines).
pagetext() { ui | sed -n "1,${1:-40}p"; }
# Evaluate JS in the current Veil tab (debug builds) and print document.title afterwards.
js() {
  MSYS_NO_PATHCONV=1 adb -s $E shell "am start -n app.veil/.MainActivity --es veil_js \"$1\"" >/dev/null 2>&1; sleep "${2:-3}"
  MSYS_NO_PATHCONV=1 adb -s $E shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  MSYS_NO_PATHCONV=1 adb -s $E shell cat /sdcard/ui.xml | python -I -c "
import sys,re,html
sys.stdin.reconfigure(encoding='utf-8'); sys.stdout.reconfigure(encoding='utf-8'); x=sys.stdin.read()
n=re.search(r'<node [^>]*class=\"android.webkit.WebView\"[^>]*>',x)
print(html.unescape(re.search(r'text=\"([^\"]*)\"',n.group(0)).group(1)) if n else 'no webview')"
}
# One line describing what is on screen: a few distinctive texts.
where() { ui | grep -oE "^(TextView|View|Button) '[^']{1,30}'" | sed -E "s/^[A-Za-z]+ '//;s/'$//" | grep -v "^$" | head -${1:-8} | tr '\n' '|'; echo; }
