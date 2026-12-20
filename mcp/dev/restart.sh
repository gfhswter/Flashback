# closes only the test game this rig started, builds, starts it again and opens the replay
S="C:/Users/kompikxd/AppData/Local/Temp/claude/s/299887444814/scratchpad"
powershell -NoProfile -Command "\$i=[int](Get-Content '$S/pid.txt'); \$p=Get-CimInstance Win32_Process -Filter \"ProcessId=\$i\"; if(\$p -and \$p.CommandLine -like '*299887444814*'){Stop-Process -Id \$i -Force; Start-Sleep 2}"
rm -f "$S"/bridge/*.json
python "$S/rig.py" || exit 1
for i in $(seq 60); do sleep 1; ls "$S/bridge" 2>/dev/null | grep -q json && break; done; sleep 5
