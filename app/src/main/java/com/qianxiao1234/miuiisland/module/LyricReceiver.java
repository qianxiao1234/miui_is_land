package com.qianxiao1234.miuiisland.module;

import android.os.Handler;
import android.util.Log;

import com.hchen.superlyricapi.LyricListener;
import com.hchen.superlyricapi.LyricView;
import com.hchen.superlyricapi.SuperLyric;
import com.hchen.superlyricapi.model.Line;
import com.hchen.superlyricapi.model.Lyric;
import com.hchen.superlyricapi.model.Stop;

import java.util.List;

/**
 * SuperLyric 歌词接收器：从系统 Binder 服务 super_lyric.v4 读取当前歌词，
 * 提取「上一行 / 当前行 / 下一行」三行文字，投递到主线程交给 IslandView 显示。
 *
 * 回调在 binder 线程，且可能在 register() 返回之前触发；这里只做数据提取与主线程投递。
 * 服务不可用或没有歌词时回调 empty，IslandView 自动回退原布局。
 */
public final class LyricReceiver {
    private static final String TAG = "AuraIslandLSP";

    /** 三行歌词（可能为 null 或空串）。 */
    public interface Callback {
        void onLyrics(String prev, String current, String next);
    }

    private final Handler main;
    private final Callback callback;
    private final LyricListener listener;
    private volatile boolean registered;

    public LyricReceiver(Handler main, Callback callback) {
        this.main = main;
        this.callback = callback;
        this.listener = new LyricListener() {
            @Override
            public void onLyric(LyricView view) {
                final String[] lines = extract(view);
                main.post(() -> callback.onLyrics(lines[0], lines[1], lines[2]));
            }

            @Override
            public void onStop(Stop stop) {
                main.post(() -> callback.onLyrics(null, null, null));
            }
        };
    }

    /** 在后台线程调用（SuperLyric API 标注 @WorkerThread）。 */
    public void register() {
        try {
            if (!SuperLyric.isAvailable()) {
                Log.i(TAG, "lyric: SuperLyric service unavailable, fallback");
                deliverEmpty();
                return;
            }
            SuperLyric.receiver().register(listener);
            registered = true;
            Log.i(TAG, "lyric: registered, api=" + SuperLyric.serverApiVersion());
            // 注册时若有在播会话，服务端会立即推一次 FULL；这里再主动拉一次兜底。
            LyricView latest = SuperLyric.receiver().latest();
            if (latest != null) {
                final String[] lines = extract(latest);
                main.post(() -> callback.onLyrics(lines[0], lines[1], lines[2]));
            }
        } catch (Throwable t) {
            Log.w(TAG, "lyric: register failed", t);
            deliverEmpty();
        }
    }

    /** 在后台线程调用。 */
    public void unregister() {
        if (!registered) return;
        try {
            SuperLyric.receiver().unregister(listener);
            Log.i(TAG, "lyric: unregistered");
        } catch (Throwable t) {
            Log.w(TAG, "lyric: unregister failed", t);
        }
        registered = false;
    }

    private void deliverEmpty() {
        main.post(() -> callback.onLyrics(null, null, null));
    }

    /** 从 LyricView 取当前行及上下行文本。 */
    private static String[] extract(LyricView view) {
        String prev = null, cur = null, next = null;
        try {
            Lyric lyric = view.getLyric();
            List<Line> lines = lyric == null ? null : lyric.getLines();
            int idx = view.getIndex();
            if (lines != null && !lines.isEmpty()) {
                if (idx - 1 >= 0 && idx - 1 < lines.size()) {
                    prev = textOf(lines.get(idx - 1));
                }
                if (idx >= 0 && idx < lines.size()) {
                    cur = textOf(lines.get(idx));
                }
                if (idx + 1 >= 0 && idx + 1 < lines.size()) {
                    next = textOf(lines.get(idx + 1));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "lyric: extract failed", t);
        }
        return new String[]{prev, cur, next};
    }

    private static String textOf(Line line) {
        if (line == null) return null;
        String text = line.getText();
        return text == null || text.isEmpty() ? null : text;
    }
}
