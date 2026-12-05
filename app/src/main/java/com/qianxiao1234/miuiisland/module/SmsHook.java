package com.qianxiao1234.miuiisland.module;

import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.telephony.SmsMessage;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * 短信验证码采集（注入 com.android.mms）。
 *
 * Hook MIUI 短信的 SmsReceiver.a(Context, Intent)——所有新短信的汇聚点，
 * intent 里带原始 pdus。解析出正文后正则提取验证码，写入 Settings.Global，
 * 由 SystemUI 侧的 IslandController 轮询读取并显示到灵动岛。
 *
 * 跨进程只传 3 个 Global 键，不依赖 Binder/广播权限：
 *   aura_island_sms_code   验证码
 *   aura_island_sms_sender 来源
 *   aura_island_sms_ts     毫秒时间戳（SystemUI 用它判断是否新验证码）
 */
public final class SmsHook {
    private static final String TAG = "AuraIslandLSP";

    public static final String KEY_CODE = "aura_island_sms_code";
    public static final String KEY_SENDER = "aura_island_sms_sender";
    public static final String KEY_BODY = "aura_island_sms_body";
    public static final String KEY_TS = "aura_island_sms_ts";
    /** 调试/伪装短信统一使用的示例验证码。 */
    public static final String DEMO_CODE = "114514";

    public static void install(XposedModule module, ClassLoader cl) {
        try {
            Class<?> receiver = Class.forName("com.android.mms.transaction.SmsReceiver", false, cl);
            Method target = null;
            for (Method m : receiver.getDeclaredMethods()) {
                // 静态方法 a(Context, Intent)：onReceive -> a(ctx,intent,false) -> a(ctx,intent)
                if (m.getName().equals("a") && m.getParameterCount() == 2
                        && m.getParameterTypes()[0] == Context.class
                        && m.getParameterTypes()[1] == Intent.class) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                Log.w(TAG, "sms hook: SmsReceiver.a(Context,Intent) not found");
                return;
            }
            target.setAccessible(true);
            module.hook(target).intercept(chain -> {
                Object[] args = chain.getArgs().toArray();
                if (args.length >= 2 && args[1] instanceof Intent intent) {
                    // 测试注入：伪装短信的 pdus 用 --esa 传进来是 String[]，短信服务
                    // 需要真正的 byte[][]。带 aura_test_pdu(hex) 时转换成合法 pdus，
                    // 让短信走完整入库→MIUI 识别→通知流程（真实验证码短信不带此 extra）。
                    String testPdu = intent.getStringExtra("aura_test_pdu");
                    if (testPdu != null) {
                        try {
                            byte[] b = hexToBytes(testPdu);
                            intent.putExtra("pdus", new byte[][]{b});
                            intent.putExtra("format", "3gpp");
                            Log.i(TAG, "sms: injected test pdu len=" + b.length);
                        } catch (Throwable t) {
                            Log.w(TAG, "sms: inject pdu failed", t);
                        }
                    }
                    try {
                        collectBody((Context) args[0], intent);
                    } catch (Throwable t) {
                        Log.w(TAG, "sms body collect failed", t);
                    }
                    // 测试模式下，SMS_RECEIVED 不会入库（Service 只处理 SMS_DELIVER，
                    // 而那是系统保护广播，adb root 也发不出）。这里直接启动一个
                    // SMS_DELIVER 的 Service intent，走真实的入库→MIUI识别→getOTP 链路。
                    if (testPdu != null) {
                        try {
                            Context ctx = (Context) args[0];
                            Intent deliver = new Intent(intent);
                            deliver.setAction("android.provider.Telephony.SMS_DELIVER");
                            deliver.setClassName(ctx.getPackageName(),
                                    "com.android.mms.transaction.SmsReceiverService");
                            deliver.putExtra("subscription", 0);
                            ctx.startService(deliver);
                            Log.i(TAG, "sms: started SMS_DELIVER service for test");
                        } catch (Throwable t) {
                            Log.w(TAG, "sms: start deliver service failed", t);
                        }
                    }
                }
                return chain.proceed(args);
            });
            // 验证码用 MIUI 自己识别的值：hook ItemExtra.getOTP()（通知构建时调用）。
            hookOtp(module, cl);
            Log.i(TAG, "Sms hooks installed (SmsReceiver.a + ItemExtra.getOTP)");
        } catch (Throwable t) {
            Log.e(TAG, "SmsHook install failed", t);
        }
    }

    /** 从 intent 的 pdus 解析完整短信正文与发件人，写入 Global（供展开态显示）。 */
    private static void collectBody(Context ctx, Intent intent) {
        Object pdusObj = intent.getSerializableExtra("pdus");
        Object[] pdus = pdusObj instanceof Object[] arr ? arr : null;
        if (pdus == null || pdus.length == 0) {
            Log.w(TAG, "sms: pdus missing (obj=" + (pdusObj == null ? "null" : pdusObj.getClass().getName()) + ")");
            return;
        }
        String format = intent.getStringExtra("format");
        StringBuilder body = new StringBuilder();
        String sender = null;
        for (Object pdu : pdus) {
            byte[] bytes = pdu instanceof byte[] b ? b : null;
            if (bytes == null) {
                Log.w(TAG, "sms: pdu not byte[] (" + (pdu == null ? "null" : pdu.getClass().getName()) + ")");
                continue;
            }
            SmsMessage msg = null;
            try {
                msg = SmsMessage.createFromPdu(bytes);
            } catch (Throwable e) {
                Log.w(TAG, "sms: createFromPdu(default) threw", e);
            }
            if (msg == null && format != null) {
                try {
                    msg = SmsMessage.createFromPdu(bytes, format);
                } catch (Throwable e) {
                    Log.w(TAG, "sms: createFromPdu(format) threw", e);
                }
            }
            if (msg == null) {
                Log.w(TAG, "sms: createFromPdu all null format=" + format + " len=" + bytes.length
                        + " head=" + toHex(bytes, Math.min(8, bytes.length)));
                continue;
            }
            if (sender == null) sender = msg.getOriginatingAddress();
            String text = msg.getMessageBody();
            Log.d(TAG, "sms: parsed sender=" + sender + " textLen=" + (text == null ? -1 : text.length()));
            if (text != null) body.append(text);
        }
        if (body.length() == 0) return;
        android.content.ContentResolver cr = ctx.getContentResolver();
        Settings.Global.putString(cr, KEY_BODY, body.toString());
        Settings.Global.putString(cr, KEY_SENDER,
                sender == null || sender.isEmpty() ? "未知号码" : sender);
        Log.i(TAG, "sms: body collected len=" + body.length());
    }

    /**
     * Hook MIUI 识别结果的实现类 getOTP()。ItemExtra.getOTP() 是接口抽象方法，
     * 不能直接 hook；真正识别出的验证码在其实现类 i.k.c.s.h.d.getOTP()（返回字段
     * f13737c），通知构建 i.b.c.a0.n.a(...) 里调用的就是它。拿到后写 Global 并打
     * 时间戳，触发 SystemUI 上岛。同一验证码重复调用不刷新时间戳（避免反复弹出）。
     */
    private static void hookOtp(XposedModule module, ClassLoader cl) {
        // 主 hook 点：具体实现类（当前 MIUI 短信版本）。
        String[] implNames = {"i.k.c.s.h.d"};
        boolean hooked = false;
        for (String name : implNames) {
            try {
                Class<?> impl = Class.forName(name, false, cl);
                Method getOtp = impl.getDeclaredMethod("getOTP");
                if (java.lang.reflect.Modifier.isAbstract(getOtp.getModifiers())) continue;
                getOtp.setAccessible(true);
                module.hook(getOtp).intercept(chain -> {
                    Object result = chain.proceed();
                    try {
                        if (result instanceof String otp && !otp.isEmpty()) publishOtp(otp);
                    } catch (Throwable t) {
                        Log.w(TAG, "sms otp publish failed", t);
                    }
                    return result;
                });
                hooked = true;
                Log.i(TAG, "ItemExtra.getOTP hooked on " + name);
                break;
            } catch (Throwable t) {
                Log.w(TAG, "hook getOTP on " + name + " failed", t);
            }
        }
        if (!hooked) Log.w(TAG, "ItemExtra.getOTP: no concrete impl hooked");
    }

    private static String lastOtp = null;

    private static void publishOtp(String otp) {
        Context ctx = currentApp();
        if (ctx == null) return;
        android.content.ContentResolver cr = ctx.getContentResolver();
        String prev = Settings.Global.getString(cr, KEY_CODE);
        if (otp.equals(prev)) return; // 同码重复回调，忽略
        Settings.Global.putString(cr, KEY_CODE, otp);
        Settings.Global.putLong(cr, KEY_TS, System.currentTimeMillis());
        lastOtp = otp;
        Log.i(TAG, "sms: MIUI OTP collected len=" + otp.length());
    }

    private static String toHex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(String.format("%02X", b[i]));
        return sb.toString();
    }

    private static byte[] hexToBytes(String hex) {
        int n = hex.length();
        byte[] out = new byte[n / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static Context currentApp() {
        try {
            Class<?> thread = Class.forName("android.app.ActivityThread");
            return (Context) thread.getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }
}
