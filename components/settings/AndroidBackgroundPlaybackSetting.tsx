'use client';

import { useEffect, useState } from 'react';
import { Icons } from '@/components/ui/Icon';
import { Switch } from '@/components/ui/Switch';

interface AndroidBridge {
  isBackgroundAudioEnabled?: () => boolean;
  setBackgroundAudioEnabled?: (enabled: boolean) => void;
}

declare global {
  interface Window {
    NetFlicksAndroid?: AndroidBridge;
  }
}

/** Android-only setting exposed by the local APK, hidden on normal web builds. */
export function AndroidBackgroundPlaybackSetting() {
  const [bridge, setBridge] = useState<AndroidBridge | null>(null);
  const [enabled, setEnabled] = useState(true);

  useEffect(() => {
    const native = window.NetFlicksAndroid;
    if (!native?.setBackgroundAudioEnabled || !native.isBackgroundAudioEnabled) return;
    setBridge(native);
    setEnabled(native.isBackgroundAudioEnabled());
  }, []);

  if (!bridge) return null;

  return (
    <div className="bg-[var(--glass-bg)] border border-[var(--glass-border)] rounded-[var(--radius-2xl)] shadow-[var(--shadow-sm)] p-6 mb-6">
      <div className="flex items-center justify-between gap-4">
        <div>
          <h2 className="text-xl font-semibold text-[var(--text-color)] inline-flex items-center gap-2">
            <Icons.Volume2 size={18} className="text-[var(--accent-color)]" />
            后台播放（Android）
          </h2>
          <p className="text-sm text-[var(--text-color-secondary)] mt-2">
            锁屏或切到其他应用时继续播放音频。Android 会停止视频轨道并降低码率，以减少流量和耗电。
          </p>
        </div>
        <Switch
          checked={enabled}
          onChange={(next) => {
            setEnabled(next);
            bridge.setBackgroundAudioEnabled?.(next);
          }}
          ariaLabel="后台播放（Android）"
        />
      </div>
    </div>
  );
}
