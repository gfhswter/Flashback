param([int]$id)
Add-Type 'using System;using System.Runtime.InteropServices;public class W{[DllImport("user32.dll")]public static extern bool SetWindowPos(IntPtr h,IntPtr a,int x,int y,int w,int t,uint f);}'
for($i=0;$i -lt 300;$i++){ $p=Get-Process -Id $id -ErrorAction SilentlyContinue; if(!$p){break}; if($p.MainWindowHandle -ne 0){[void][W]::SetWindowPos($p.MainWindowHandle,[IntPtr]1,-9000,100,0,0,0x11)}; Start-Sleep -Milliseconds 200 }
