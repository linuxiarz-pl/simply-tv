#!/usr/bin/env bash
# Quick terminal remote control for Android TV / simply-tv
set -euo pipefail

echo "=========================================================="
echo "           PILOT TERMINALOWY DLA ANDROID TV               "
echo "=========================================================="
echo "  [Strzałki / WASD] : Nawigacja (Góra, Dół, Lewo, Prawo)  "
echo "  [Enter / Spacja]  : Wybór (OK / D-Pad Center)           "
echo "  [Backspace / Esc] : Wstecz (Back)                       "
echo "  [h]               : Ekran startowy (Home)               "
echo "  [t]               : Wpisz cały tekst/IP bezpośrednio    "
echo "  [0 - 9]           : Wybór numeru kanału                 "
echo "  [q / Ctrl+C]      : Wyjście z pilota                    "
echo "=========================================================="
echo ""

# Read single key without Enter
while true; do
    # Read up to 3 bytes for escape sequences (arrow keys)
    IFS= read -rsn1 key
    if [[ $key == $'\x1b' ]]; then
        read -rsn2 -t 0.1 rest || rest=""
        key+="$rest"
    fi

    case "$key" in
        $'\x1b[A'|[wW])
            echo -ne "\r▲ Góra   "
            adb shell input keyevent 19 >/dev/null 2>&1
            ;;
        $'\x1b[B'|[sS])
            echo -ne "\r▼ Dół    "
            adb shell input keyevent 20 >/dev/null 2>&1
            ;;
        $'\x1b[D'|[aA])
            echo -ne "\r◄ Lewo   "
            adb shell input keyevent 21 >/dev/null 2>&1
            ;;
        $'\x1b[C'|[dD])
            echo -ne "\r► Prawo  "
            adb shell input keyevent 22 >/dev/null 2>&1
            ;;
        ""|$' '|[oO])
            echo -ne "\r● OK     "
            adb shell input keyevent 66 >/dev/null 2>&1
            ;;
        $'\x1b'|$'\x7f'|[bB])
            echo -ne "\r↩ Wstecz "
            adb shell input keyevent 4 >/dev/null 2>&1
            ;;
        [hH])
            echo -ne "\r🏠 Home   "
            adb shell input keyevent 3 >/dev/null 2>&1
            ;;
        [tT])
            echo ""
            read -r -p "Wpisz tekst (np. adres IP lub hasło) i wciśnij Enter: " input_text
            if [ -n "$input_text" ]; then
                # Escape spaces for adb
                escaped_text=$(echo "$input_text" | sed 's/ /%s/g')
                adb shell input text "$escaped_text" >/dev/null 2>&1
                echo "Wysłano tekst: $input_text"
            fi
            ;;
        [0-9])
            echo -ne "\rCyfra: $key"
            adb shell input keyevent $((key + 7)) >/dev/null 2>&1
            ;;
        [qQ])
            echo -e "\nZakończono działanie pilota."
            exit 0
            ;;
        *)
            ;;
    esac
done

