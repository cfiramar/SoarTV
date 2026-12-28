package io.soartv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import java.util.ArrayList;
import java.util.List;

/**
 * Modular 60fps Canvas screen renderer &amp; row builder for SoarTV's Phone Mirroring screen
 * ({@code SCREEN_MIRROR}).
 *
 * <p><b>Why:</b> Keeps {@link HomeView} clean and modular (matching {@link GamingScreenRenderer}
 * and {@link SmartHomeScreenRenderer}) while rendering a calm, crystal-clear Twilight Aurora
 * Liquid Glass mirroring hub with live TV Cast identity, scannable QR code for iPhone &amp; Android
 * guests, and 1-click actions with zero allocations inside {@code onDraw}.
 */
final class MirrorScreenRenderer {

    private final Paint bannerFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bannerStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint qrBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bannerRect = new RectF();
    private final RectF pillRect = new RectF();
    private final RectF qrBoxRect = new RectF();
    private final RectF qrImgRect = new RectF();

    private String cachedQrUrl = "";
    private Bitmap cachedQrBitmap = null;

    /** Builds the uniform 16:9 action cards for {@code SCREEN_MIRROR}. */
    void buildMirrorScreenRows(
            Context c,
            String lanUrl,
            List<HomeView.BrowserRow> outRows) {
        if (c == null || outRows == null) return;
        PhoneMirrorManager mgr = PhoneMirrorManager.get(c);
        PhoneMirrorManager.MirrorSessionState st = mgr.loadState();
        PhoneMirrorManager.ReceiverAppInfo airPlay = mgr.findInstalledAirPlayReceiver();
        String tvName = TvDeviceIdentity.get(c).getDeviceName();

        List<HomeView.ActionCard> cards = new ArrayList<>();

        String directTitle = (st.active && PhoneMirrorManager.MODE_SCREEN.equals(st.mode))
                ? Ui.tr("Return to Active Mirror")
                : Ui.tr("Start Phone Mirroring");
        String directSub = (st.active && !st.deviceName.isEmpty())
                ? (Ui.tr("Connected: ") + st.deviceName)
                : Ui.tr("Android 1-tap screen + audio · QR ready");
        cards.add(new HomeView.ActionCard(
                "mirror_start_direct",
                directTitle,
                directSub,
                "cast",
                0xFF2563EB,
                0xFF1D4ED8,
                null));

        if (airPlay != null) {
            cards.add(new HomeView.ActionCard(
                    "mirror_iphone_airplay",
                    Ui.tr("iPhone & Mac (AirPlay)"),
                    Ui.tr("Launch ") + airPlay.displayName + " · " + Ui.tr("Control Center"),
                    "tv",
                    0xFF2C2D31,
                    0xFF232428,
                    null));
        } else {
            cards.add(new HomeView.ActionCard(
                    "mirror_iphone_airplay",
                    Ui.tr("iPhone & Mac (AirPlay)"),
                    Ui.tr("Install free AirPlay Receiver on TV"),
                    "tv",
                    0xFF2C2D31,
                    0xFF232428,
                    null));
        }

        cards.add(new HomeView.ActionCard(
                "mirror_cast_media",
                Ui.tr("Cast Photos & Videos"),
                Ui.tr("Scan QR on iPhone or Android · No app needed"),
                "gallery_mixed",
                0xFF2C2D31,
                0xFF232428,
                null));

        cards.add(new HomeView.ActionCard(
                "mirror_system_cast",
                Ui.tr("Google Cast Settings"),
                Ui.tr("Built-in Cast name: ") + tvName,
                "wifi",
                0xFF2C2D31,
                0xFF232428,
                null));

        outRows.add(new HomeView.BrowserRow(
                HomeView.ROW_ACTIONS,
                Ui.tr("Mirror & Cast Options"),
                null,
                null,
                null,
                null,
                cards,
                null));
    }

    /**
     * Draws the top Liquid Glass Phone Mirroring banner (TV name, live ready/mirroring pill,
     * Android &amp; iPhone 2-line quick guide, and scannable QR code) with zero per-frame allocations,
     * returning the next vertical Y position for the action cards row below it.
     */
    float drawMirrorHeaderBanner(
            Canvas canvas,
            Context c,
            float y,
            float w,
            float k,
            float margin,
            String lanUrl,
            boolean darkMode,
            Paint titlePaint,
            Paint subPaint) {
        if (canvas == null || c == null) return y;
        PhoneMirrorManager mgr = PhoneMirrorManager.get(c);
        PhoneMirrorManager.MirrorSessionState st = mgr.loadState();
        PhoneMirrorManager.ReceiverAppInfo airPlay = mgr.findInstalledAirPlayReceiver();
        String tvName = TvDeviceIdentity.get(c).getDeviceName();

        float left = margin * k;
        float right = w - margin * k;
        float top = y + 18f * k;
        float bannerH = 264f * k;
        float radius = 28f * k;

        bannerRect.set(left, top, right, top + bannerH);
        bannerFill.setStyle(Paint.Style.FILL);
        bannerFill.setColor(darkMode ? 0x22FFFFFF : 0xCCFFFFFF);
        canvas.drawRoundRect(bannerRect, radius, radius, bannerFill);

        bannerStroke.setStyle(Paint.Style.STROKE);
        bannerStroke.setStrokeWidth(Math.max(1f, 1.5f * k));
        bannerStroke.setColor(darkMode ? 0x38FFFFFF : 0x24000000);
        canvas.drawRoundRect(bannerRect, radius, radius, bannerStroke);

        // Right-side QR card
        float qrCardSize = 216f * k;
        float qrCardLeft = right - 26f * k - qrCardSize;
        float qrCardTop = top + (bannerH - qrCardSize) * 0.5f;
        qrBoxRect.set(qrCardLeft, qrCardTop, qrCardLeft + qrCardSize, qrCardTop + qrCardSize);
        qrBgPaint.setStyle(Paint.Style.FILL);
        qrBgPaint.setColor(0xF8FFFFFF);
        canvas.drawRoundRect(qrBoxRect, 20f * k, 20f * k, qrBgPaint);

        String targetUrl = (lanUrl != null && !lanUrl.isEmpty()) ? (lanUrl + "/mirror") : "";
        Bitmap qrBmp = resolveCachedQr(targetUrl, Math.max(160, Math.round(176f * k)));
        if (qrBmp != null) {
            float pad = 16f * k;
            qrImgRect.set(qrBoxRect.left + pad, qrBoxRect.top + pad * 0.7f,
                    qrBoxRect.right - pad, qrBoxRect.right - qrBoxRect.left + qrBoxRect.top - pad * 1.3f);
            float imgS = qrCardSize - 42f * k;
            float imgL = qrBoxRect.left + (qrCardSize - imgS) * 0.5f;
            float imgT = qrBoxRect.top + 12f * k;
            qrImgRect.set(imgL, imgT, imgL + imgS, imgT + imgS);
            canvas.drawBitmap(qrBmp, null, qrImgRect, null);
        }
        int savedSubColor = subPaint.getColor();
        float savedSubSize = subPaint.getTextSize();
        Paint.Align savedAlign = subPaint.getTextAlign();

        subPaint.setColor(0xFF141824);
        subPaint.setTextSize(15f * k);
        subPaint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(Ui.tr("Scan to Cast"), qrBoxRect.centerX(), qrBoxRect.bottom - 10f * k, subPaint);
        subPaint.setTextAlign(savedAlign);

        // Left-side text block
        float textX = left + 34f * k;
        float pillY = top + 28f * k;
        float pillH = 38f * k;
        String statusText = (st.active && !st.deviceName.isEmpty())
                ? (Ui.tr("Live Mirroring") + " · " + st.deviceName)
                : (Ui.tr("Ready on Wi-Fi") + " · " + tvName);
        subPaint.setTextSize(18f * k);
        float pillW = Math.min(qrCardLeft - textX - 24f * k, subPaint.measureText(statusText) + 52f * k);
        pillRect.set(textX, pillY, textX + pillW, pillY + pillH);
        bannerFill.setColor(darkMode ? 0x2634D399 : 0x2410B981);
        canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, bannerFill);
        bannerStroke.setColor(0x7034D399);
        canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, bannerStroke);

        dotPaint.setColor(0xFF34D399);
        canvas.drawCircle(textX + 20f * k, pillRect.centerY(), 5.5f * k, dotPaint);
        subPaint.setColor(darkMode ? 0xFF6EE7B7 : 0xFF047857);
        canvas.drawText(statusText, textX + 34f * k, pillRect.centerY() + 6.5f * k, subPaint);

        int savedTitleColor = titlePaint.getColor();
        float savedTitleSize = titlePaint.getTextSize();
        titlePaint.setColor(darkMode ? 0xFFFFFFFF : 0xFF1D1D1F);
        titlePaint.setTextSize(42f * k);
        canvas.drawText(Ui.tr("Phone Mirroring"), textX, pillRect.bottom + 54f * k, titlePaint);

        subPaint.setColor(darkMode ? 0xFFD8DCE6 : 0xFF42454C);
        subPaint.setTextSize(21f * k);
        canvas.drawText(
                Ui.tr("Android: Open SoarTV Remote -> Mirror -> Start Screen Mirroring (or Cast / Smart View)"),
                textX, pillRect.bottom + 98f * k, subPaint);

        String iosGuide = airPlay != null
                ? (Ui.tr("iPhone & Mac: Swipe Control Center -> Screen Mirroring -> ") + tvName + " (" + airPlay.displayName + ")")
                : Ui.tr("iPhone & Mac: Scan the QR code to cast photos & videos, or install AirPlay Receiver below");
        canvas.drawText(iosGuide, textX, pillRect.bottom + 132f * k, subPaint);

        if (lanUrl != null && !lanUrl.isEmpty()) {
            subPaint.setColor(darkMode ? 0xFF93C5FD : 0xFF2563EB);
            subPaint.setTextSize(18f * k);
            canvas.drawText(lanUrl + "/mirror", textX, pillRect.bottom + 168f * k, subPaint);
        }

        titlePaint.setColor(savedTitleColor);
        titlePaint.setTextSize(savedTitleSize);
        subPaint.setColor(savedSubColor);
        subPaint.setTextSize(savedSubSize);
        return top + bannerH + 28f * k;
    }

    private Bitmap resolveCachedQr(String url, int px) {
        if (url == null || url.isEmpty()) return null;
        if (url.equals(cachedQrUrl) && cachedQrBitmap != null && !cachedQrBitmap.isRecycled()) {
            return cachedQrBitmap;
        }
        try {
            Bitmap bmp = Qr.encode(url, px, 2, 0xFF111827, 0xFFFFFFFF);
            if (bmp != null) {
                if (cachedQrBitmap != null && !cachedQrBitmap.isRecycled()) {
                    cachedQrBitmap.recycle();
                }
                cachedQrBitmap = bmp;
                cachedQrUrl = url;
            }
        } catch (Throwable ignored) {
        }
        return cachedQrBitmap;
    }
}
