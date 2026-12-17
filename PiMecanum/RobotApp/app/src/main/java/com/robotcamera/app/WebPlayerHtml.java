package com.robotcamera.app;

/**
 * Giao diện Web Player phong cách Outplayed cho luồng video Robot Camera:
 * - Giao diện Dark Gaming cao cấp (Outplayed style).
 * - Thanh Timeline 24 TIẾNG tự động co giãn linh hoạt (24-Hour DVR Buffer).
 * - Tự động phát hiện và kết nối lại Camera theo thời gian thực (KHÔNG CẦN BẤM F5).
 * - Nút "● LIVE" / "⚡ VỀ LIVE" nhảy ngay về thời gian thực (Zero Latency < 30ms).
 * - Quản lý Danh sách đoạn cắt (Clips List): Cắt nhanh 15s/30s/60s hoặc vùng In-Out.
 * - Fix triệt để lỗi tải clip: Chỉ tải đúng từ điểm đầu đến điểm cuối đã chọn (không bị kéo tới live).
 * - Nút Play/Pause, tua 2s, tốc độ phát (0.5x, 1x, 2x), Chụp ảnh, Toàn màn hình.
 */
public final class WebPlayerHtml {

    private WebPlayerHtml() {}

    public static String getHtml(int port) {
        StringBuilder sb = new StringBuilder(120000);
        appendHeadAndStyles(sb);
        appendBodyHtml(sb);
        appendFixWebmScript(sb);
        appendAppScript(sb);
        return sb.toString();
    }

    private static void appendHeadAndStyles(StringBuilder sb) {
        sb.append("<!DOCTYPE html>\n" +
"<html lang=\"vi\">\n" +
"<head>\n" +
"  <meta charset=\"UTF-8\">\n" +
"  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no\">\n" +
"  <title>Robot Camera · Outplayed 24H DVR Player</title>\n" +
"  <style>\n" +
"    :root {\n" +
"      --bg-base: #0B0E14;\n" +
"      --bg-surface: #121824;\n" +
"      --bg-card: #182030;\n" +
"      --bg-card-hover: #222C42;\n" +
"      --primary: #00F0FF;\n" +
"      --primary-glow: rgba(0, 240, 255, 0.4);\n" +
"      --live-red: #EF4444;\n" +
"      --live-glow: rgba(239, 68, 68, 0.45);\n" +
"      --accent: #8B5CF6;\n" +
"      --text-main: #F8FAFC;\n" +
"      --text-muted: #94A3B8;\n" +
"      --border: #2A364F;\n" +
"      --trim-range: rgba(0, 240, 255, 0.28);\n" +
"      --trim-border: #00F0FF;\n" +
"      --success: #10B981;\n" +
"    }\n" +
"    * { box-sizing: border-box; margin: 0; padding: 0; user-select: none; }\n" +
"    body {\n" +
"      background: var(--bg-base);\n" +
"      color: var(--text-main);\n" +
"      font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, 'Helvetica Neue', sans-serif;\n" +
"      min-height: 100vh;\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      overflow-x: hidden;\n" +
"    }\n" +
"    /* Header */\n" +
"    header {\n" +
"      background: var(--bg-surface);\n" +
"      border-bottom: 1px solid var(--border);\n" +
"      padding: 12px 24px;\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      justify-content: space-between;\n" +
"    }\n" +
"    .logo-box {\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      gap: 12px;\n" +
"    }\n" +
"    .logo-badge {\n" +
"      background: linear-gradient(135deg, #00F0FF, #3B82F6);\n" +
"      color: #0B0E14;\n" +
"      font-weight: 900;\n" +
"      font-size: 13px;\n" +
"      padding: 4px 8px;\n" +
"      border-radius: 6px;\n" +
"      letter-spacing: 1px;\n" +
"    }\n" +
"    .logo-title {\n" +
"      font-size: 16px;\n" +
"      font-weight: 700;\n" +
"      letter-spacing: 0.5px;\n" +
"      background: linear-gradient(90deg, #FFFFFF, #94A3B8);\n" +
"      -webkit-background-clip: text;\n" +
"      -webkit-text-fill-color: transparent;\n" +
"    }\n" +
"    .header-status {\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      gap: 14px;\n" +
"    }\n" +
"    .stat-pill {\n" +
"      background: var(--bg-card);\n" +
"      border: 1px solid var(--border);\n" +
"      padding: 4px 12px;\n" +
"      border-radius: 20px;\n" +
"      font-size: 11.5px;\n" +
"      font-family: monospace;\n" +
"      color: var(--text-muted);\n" +
"    }\n" +
"    .stat-pill span { color: var(--primary); font-weight: 700; }\n" +
"\n" +
"    /* Main Viewport Layout */\n" +
"    main {\n" +
"      flex: 1;\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      max-width: 1440px;\n" +
"      width: 100%;\n" +
"      margin: 0 auto;\n" +
"      padding: 16px 20px 28px 20px;\n" +
"      gap: 16px;\n" +
"    }\n" +
"    .viewport-card {\n" +
"      position: relative;\n" +
"      background: #000;\n" +
"      border-radius: 12px;\n" +
"      overflow: hidden;\n" +
"      border: 1px solid var(--border);\n" +
"      box-shadow: 0 10px 30px rgba(0, 0, 0, 0.7);\n" +
"      aspect-ratio: 16 / 9;\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      justify-content: center;\n" +
"    }\n" +
"    canvas {\n" +
"      width: 100%;\n" +
"      height: 100%;\n" +
"      object-fit: contain;\n" +
"      display: block;\n" +
"    }\n" +
"    /* Overlay Over Canvas */\n" +
"    .viewport-overlay {\n" +
"      position: absolute;\n" +
"      top: 14px;\n" +
"      left: 14px;\n" +
"      display: flex;\n" +
"      gap: 8px;\n" +
"      pointer-events: none;\n" +
"      z-index: 5;\n" +
"    }\n" +
"    .live-indicator {\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      gap: 6px;\n" +
"      background: rgba(18, 24, 36, 0.85);\n" +
"      backdrop-filter: blur(8px);\n" +
"      padding: 5px 12px;\n" +
"      border-radius: 6px;\n" +
"      font-size: 11px;\n" +
"      font-weight: 700;\n" +
"      letter-spacing: 0.5px;\n" +
"      border: 1px solid rgba(255, 255, 255, 0.1);\n" +
"    }\n" +
"    .live-dot {\n" +
"      width: 8px;\n" +
"      height: 8px;\n" +
"      border-radius: 50%;\n" +
"      background: var(--live-red);\n" +
"      box-shadow: 0 0 10px var(--live-red);\n" +
"      animation: pulse 1.2s infinite;\n" +
"    }\n" +
"    @keyframes pulse {\n" +
"      0%, 100% { opacity: 1; transform: scale(1); }\n" +
"      50% { opacity: 0.4; transform: scale(0.85); }\n" +
"    }\n" +
"    .live-dot.paused {\n" +
"      background: #F59E0B;\n" +
"      box-shadow: none;\n" +
"      animation: none;\n" +
"    }\n" +
"    .flash-shutter {\n" +
"      position: absolute;\n" +
"      inset: 0;\n" +
"      background: white;\n" +
"      opacity: 0;\n" +
"      pointer-events: none;\n" +
"      transition: opacity 0.12s ease-out;\n" +
"      z-index: 6;\n" +
"    }\n" +
"    /* Standby Banner with Radar Pulse */\n" +
"    .standby-box {\n" +
"      position: absolute;\n" +
"      inset: 0;\n" +
"      background: rgba(11, 14, 20, 0.94);\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      align-items: center;\n" +
"      justify-content: center;\n" +
"      gap: 14px;\n" +
"      text-align: center;\n" +
"      padding: 24px;\n" +
"      z-index: 10;\n" +
"      transition: opacity 0.3s ease;\n" +
"    }\n" +
"    .radar-spinner {\n" +
"      width: 54px;\n" +
"      height: 54px;\n" +
"      border: 3px solid rgba(0, 240, 255, 0.2);\n" +
"      border-top-color: var(--primary);\n" +
"      border-radius: 50%;\n" +
"      animation: spin 1s linear infinite;\n" +
"    }\n" +
"    @keyframes spin { 100% { transform: rotate(360deg); } }\n" +
"    .standby-box h2 { font-size: 19px; color: #F8FAFC; font-weight: 700; }\n" +
"    .standby-box p { font-size: 13.5px; color: var(--text-muted); max-width: 480px; line-height: 1.6; }\n" +
"    .standby-hint {\n" +
"      background: rgba(0, 240, 255, 0.08);\n" +
"      border: 1px dashed var(--primary);\n" +
"      padding: 8px 16px;\n" +
"      border-radius: 8px;\n" +
"      color: var(--primary);\n" +
"      font-size: 13px;\n" +
"      font-weight: 600;\n" +
"    }\n" +
"\n" +
"    /* Controls Deck */\n" +
"    .controls-deck {\n" +
"      background: var(--bg-surface);\n" +
"      border: 1px solid var(--border);\n" +
"      border-radius: 12px;\n" +
"      padding: 16px 20px;\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      gap: 14px;\n" +
"    }\n" +
"    /* Timeline Container */\n" +
"    .timeline-container {\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      gap: 8px;\n" +
"    }\n" +
"    .timeline-header {\n" +
"      display: flex;\n" +
"      justify-content: space-between;\n" +
"      align-items: center;\n" +
"      font-size: 12px;\n" +
"      font-family: monospace;\n" +
"      color: var(--text-muted);\n" +
"    }\n" +
"    .zoom-group {\n" +
"      display: flex;\n" +
"      gap: 4px;\n" +
"    }\n" +
"    .btn-zoom {\n" +
"      background: var(--bg-card);\n" +
"      border: 1px solid var(--border);\n" +
"      color: var(--text-muted);\n" +
"      font-size: 11px;\n" +
"      padding: 3px 8px;\n" +
"      border-radius: 4px;\n" +
"      cursor: pointer;\n" +
"    }\n" +
"    .btn-zoom.active {\n" +
"      background: var(--primary);\n" +
"      color: #0B0E14;\n" +
"      font-weight: 700;\n" +
"      border-color: var(--primary);\n" +
"    }\n" +
"    .timeline-track {\n" +
"      position: relative;\n" +
"      height: 40px;\n" +
"      background: var(--bg-card);\n" +
"      border-radius: 8px;\n" +
"      border: 1px solid var(--border);\n" +
"      cursor: pointer;\n" +
"      overflow: hidden;\n" +
"    }\n" +
"    .timeline-recorded-bar {\n" +
"      position: absolute;\n" +
"      top: 0; left: 0; bottom: 0;\n" +
"      background: linear-gradient(90deg, rgba(0, 240, 255, 0.15), rgba(0, 240, 255, 0.35));\n" +
"      width: 0%;\n" +
"      pointer-events: none;\n" +
"      border-right: 1px solid var(--primary);\n" +
"    }\n" +
"    .timeline-trim-region {\n" +
"      position: absolute;\n" +
"      top: 0; bottom: 0;\n" +
"      background: var(--trim-range);\n" +
"      border-left: 2px solid var(--trim-border);\n" +
"      border-right: 2px solid var(--trim-border);\n" +
"      display: none;\n" +
"      z-index: 2;\n" +
"      pointer-events: none;\n" +
"    }\n" +
"    .timeline-playhead {\n" +
"      position: absolute;\n" +
"      top: 0; bottom: 0;\n" +
"      width: 3px;\n" +
"      background: #FFF;\n" +
"      box-shadow: 0 0 10px #FFF;\n" +
"      pointer-events: none;\n" +
"      transform: translateX(-50%);\n" +
"      left: 0%;\n" +
"      z-index: 3;\n" +
"    }\n" +
"    .timeline-playhead::after {\n" +
"      content: '';\n" +
"      position: absolute;\n" +
"      top: -2px;\n" +
"      left: -5px;\n" +
"      width: 13px;\n" +
"      height: 13px;\n" +
"      background: #FFF;\n" +
"      border-radius: 50%;\n" +
"      box-shadow: 0 0 8px rgba(255,255,255,0.9);\n" +
"    }\n" +
"    /* Ruler marks */\n" +
"    .timeline-ruler {\n" +
"      display: flex;\n" +
"      justify-content: space-between;\n" +
"      font-size: 10px;\n" +
"      font-family: monospace;\n" +
"      color: #64748B;\n" +
"      padding: 0 4px;\n" +
"    }\n" +
"\n" +
"    /* Control Rows */\n" +
"    .control-row {\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      justify-content: space-between;\n" +
"      gap: 10px;\n" +
"      flex-wrap: wrap;\n" +
"    }\n" +
"    .ctrl-group {\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      gap: 8px;\n" +
"      flex-wrap: wrap;\n" +
"    }\n" +
"    button, select {\n" +
"      background: var(--bg-card);\n" +
"      color: var(--text-main);\n" +
"      border: 1px solid var(--border);\n" +
"      padding: 8px 14px;\n" +
"      border-radius: 8px;\n" +
"      font-size: 13px;\n" +
"      font-weight: 600;\n" +
"      cursor: pointer;\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      gap: 6px;\n" +
"      transition: all 0.15s ease;\n" +
"    }\n" +
"    button:hover, select:hover {\n" +
"      background: var(--bg-card-hover);\n" +
"      border-color: #475569;\n" +
"    }\n" +
"    button:active { transform: scale(0.97); }\n" +
"\n" +
"    .btn-live {\n" +
"      background: rgba(239, 68, 68, 0.15);\n" +
"      border: 1px solid var(--live-red);\n" +
"      color: #FCA5A5;\n" +
"      padding: 8px 18px;\n" +
"      border-radius: 20px;\n" +
"      font-weight: 700;\n" +
"    }\n" +
"    .btn-live.is-behind {\n" +
"      background: var(--live-red);\n" +
"      color: #FFF;\n" +
"      box-shadow: 0 0 15px var(--live-glow);\n" +
"      animation: liveWiggle 1s infinite alternate;\n" +
"    }\n" +
"    @keyframes liveWiggle { from { transform: scale(1); } to { transform: scale(1.04); } }\n" +
"\n" +
"    .btn-clip-action {\n" +
"      background: rgba(0, 240, 255, 0.12);\n" +
"      border: 1px solid var(--primary);\n" +
"      color: var(--primary);\n" +
"    }\n" +
"    .btn-clip-action:hover {\n" +
"      background: var(--primary);\n" +
"      color: #0B0E14;\n" +
"      box-shadow: 0 0 12px var(--primary-glow);\n" +
"    }\n" +
"\n" +
"    /* Clips List Section (Danh Sách Đoạn Cắt) */\n" +
"    .clips-section {\n" +
"      background: var(--bg-surface);\n" +
"      border: 1px solid var(--border);\n" +
"      border-radius: 12px;\n" +
"      padding: 16px 20px;\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      gap: 12px;\n" +
"    }\n" +
"    .clips-header {\n" +
"      display: flex;\n" +
"      justify-content: space-between;\n" +
"      align-items: center;\n" +
"    }\n" +
"    .clips-header h3 {\n" +
"      font-size: 14.5px;\n" +
"      font-weight: 700;\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      gap: 8px;\n" +
"      color: #F8FAFC;\n" +
"    }\n" +
"    .clips-count-badge {\n" +
"      background: var(--primary);\n" +
"      color: #0B0E14;\n" +
"      padding: 2px 7px;\n" +
"      border-radius: 10px;\n" +
"      font-size: 11px;\n" +
"      font-weight: 800;\n" +
"    }\n" +
"    .clips-grid {\n" +
"      display: grid;\n" +
"      grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));\n" +
"      gap: 12px;\n" +
"      max-height: 380px;\n" +
"      overflow-y: auto;\n" +
"      padding-right: 4px;\n" +
"    }\n" +
"    .clip-card {\n" +
"      background: var(--bg-card);\n" +
"      border: 1px solid var(--border);\n" +
"      border-radius: 8px;\n" +
"      padding: 10px;\n" +
"      display: flex;\n" +
"      gap: 12px;\n" +
"      align-items: center;\n" +
"      transition: border-color 0.2s;\n" +
"    }\n" +
"    .clip-card:hover { border-color: var(--primary); }\n" +
"    .clip-thumb {\n" +
"      width: 88px;\n" +
"      height: 52px;\n" +
"      border-radius: 6px;\n" +
"      object-fit: cover;\n" +
"      background: #000;\n" +
"      border: 1px solid rgba(255, 255, 255, 0.1);\n" +
"    }\n" +
"    .clip-info {\n" +
"      flex: 1;\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      gap: 4px;\n" +
"      min-width: 0;\n" +
"    }\n" +
"    .clip-name {\n" +
"      font-size: 13px;\n" +
"      font-weight: 700;\n" +
"      white-space: nowrap;\n" +
"      overflow: hidden;\n" +
"      text-overflow: ellipsis;\n" +
"    }\n" +
"    .clip-time {\n" +
"      font-size: 11px;\n" +
"      color: var(--text-muted);\n" +
"      font-family: monospace;\n" +
"    }\n" +
"    .clip-actions {\n" +
"      display: flex;\n" +
"      gap: 6px;\n" +
"      margin-top: 2px;\n" +
"    }\n" +
"    .clip-btn {\n" +
"      padding: 4px 8px;\n" +
"      font-size: 11px;\n" +
"      border-radius: 5px;\n" +
"    }\n" +
"    .clip-empty {\n" +
"      grid-column: 1 / -1;\n" +
"      text-align: center;\n" +
"      padding: 24px;\n" +
"      color: var(--text-muted);\n" +
"      font-size: 13px;\n" +
"      border: 1px dashed var(--border);\n" +
"      border-radius: 8px;\n" +
"    }\n" +
"\n" +
"    /* Progress Modal */\n" +
"    .export-progress-bar {\n" +
"      height: 6px;\n" +
"      background: var(--bg-card);\n" +
"      border-radius: 3px;\n" +
"      overflow: hidden;\n" +
"      margin-top: 6px;\n" +
"      display: none;\n" +
"    }\n" +
"    .export-progress-fill {\n" +
"      height: 100%;\n" +
"      background: linear-gradient(90deg, #00F0FF, #10B981);\n" +
"      width: 0%;\n" +
"      transition: width 0.1s linear;\n" +
"    }\n" +
"\n" +
"    /* Toast */\n" +
"    #toast {\n" +
"      position: fixed;\n" +
"      bottom: 24px;\n" +
"      right: 24px;\n" +
"      background: var(--bg-card);\n" +
"      color: var(--text-main);\n" +
"      padding: 10px 18px;\n" +
"      border-radius: 8px;\n" +
"      border: 1px solid var(--primary);\n" +
"      box-shadow: 0 8px 24px rgba(0,0,0,0.8);\n" +
"      font-size: 13px;\n" +
"      opacity: 0;\n" +
"      pointer-events: none;\n" +
"      transform: translateY(12px);\n" +
"      transition: all 0.25s ease;\n" +
"      z-index: 100;\n" +
"    }\n" +
"    #toast.show { opacity: 1; transform: translateY(0); }\n" +
"\n" +
"    /* Unified Hub Section (Models 3D & Clips) */\n" +
"    .unified-hub-section {\n" +
"      background: var(--bg-surface);\n" +
"      border: 1px solid var(--border);\n" +
"      border-radius: 10px;\n" +
"      padding: 16px;\n" +
"      margin-bottom: 20px;\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      gap: 14px;\n" +
"    }\n" +
"    @media (max-width: 576px) {\n" +
"      .pc-only-3d, #unitModal {\n" +
"        display: none !important;\n" +
"      }\n" +
"    }\n" +
"    .unified-hub-header {\n" +
"      display: flex;\n" +
"      justify-content: space-between;\n" +
"      align-items: center;\n" +
"      flex-wrap: wrap;\n" +
"      gap: 10px;\n" +
"    }\n" +
"    .unified-hub-title {\n" +
"      font-size: 14px;\n" +
"      font-weight: 800;\n" +
"      color: var(--primary);\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      gap: 8px;\n" +
"      letter-spacing: 0.04em;\n" +
"    }\n" +
"    .unified-hub-sub {\n" +
"      font-size: 11px;\n" +
"      color: var(--text-muted);\n" +
"    }\n" +
"    .unified-hub-actions {\n" +
"      display: flex;\n" +
"      gap: 8px;\n" +
"      flex-wrap: wrap;\n" +
"    }\n" +
"    .btn-hub-action {\n" +
"      padding: 7px 14px;\n" +
"      font-size: 12px;\n" +
"      font-weight: 700;\n" +
"      border-radius: 6px;\n" +
"      border: 1px solid var(--border);\n" +
"      background: var(--bg-card);\n" +
"      color: var(--text-main);\n" +
"      cursor: pointer;\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      gap: 6px;\n" +
"      transition: all 0.2s;\n" +
"    }\n" +
"    .btn-hub-action:hover {\n" +
"      border-color: var(--primary);\n" +
"      background: var(--bg-card-hover);\n" +
"      transform: translateY(-1px);\n" +
"    }\n" +
"    .btn-hub-action.primary {\n" +
"      border-color: var(--primary);\n" +
"      color: var(--primary);\n" +
"      background: rgba(0,240,255,0.08);\n" +
"    }\n" +
"    .btn-hub-action.glb {\n" +
"      border-color: #8B5CF6;\n" +
"      color: #8B5CF6;\n" +
"      background: rgba(139,92,246,0.08);\n" +
"    }\n" +
"    .unified-tab-bar {\n" +
"      display: flex;\n" +
"      gap: 8px;\n" +
"      border-bottom: 1px solid var(--border);\n" +
"      padding-bottom: 8px;\n" +
"      overflow-x: auto;\n" +
"    }\n" +
"    .hub-tab {\n" +
"      padding: 6px 14px;\n" +
"      font-size: 12px;\n" +
"      border-radius: 6px;\n" +
"      border: 1px solid transparent;\n" +
"      background: transparent;\n" +
"      color: var(--text-muted);\n" +
"      cursor: pointer;\n" +
"      white-space: nowrap;\n" +
"      transition: all 0.15s;\n" +
"    }\n" +
"    .hub-tab:hover {\n" +
"      color: var(--text-main);\n" +
"    }\n" +
"    .hub-tab.active {\n" +
"      background: var(--bg-card);\n" +
"      border-color: var(--primary);\n" +
"      color: var(--primary);\n" +
"      font-weight: 700;\n" +
"    }\n" +
"    .hub-grid {\n" +
"      display: grid;\n" +
"      grid-template-columns: repeat(auto-fill, minmax(290px, 1fr));\n" +
"      gap: 12px;\n" +
"      max-height: 480px;\n" +
"      overflow-y: auto;\n" +
"      padding-right: 4px;\n" +
"    }\n" +
"    .asset-card {\n" +
"      background: var(--bg-card);\n" +
"      border: 1px solid var(--border);\n" +
"      border-radius: 8px;\n" +
"      padding: 12px;\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      gap: 8px;\n" +
"      transition: all 0.2s;\n" +
"    }\n" +
"    .asset-card:hover {\n" +
"      border-color: var(--primary);\n" +
"      transform: translateY(-2px);\n" +
"      box-shadow: 0 4px 16px rgba(0,0,0,0.4);\n" +
"    }\n" +
"    .asset-card-top {\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      gap: 10px;\n" +
"    }\n" +
"    .asset-thumb-box {\n" +
"      width: 52px;\n" +
"      height: 52px;\n" +
"      border-radius: 6px;\n" +
"      background: rgba(0,0,0,0.3);\n" +
"      border: 1px solid rgba(255,255,255,0.08);\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      justify-content: center;\n" +
"      font-size: 26px;\n" +
"      flex-shrink: 0;\n" +
"      overflow: hidden;\n" +
"    }\n" +
"    .asset-thumb-img {\n" +
"      width: 100%;\n" +
"      height: 100%;\n" +
"      object-fit: cover;\n" +
"    }\n" +
"    .asset-card-info {\n" +
"      flex: 1;\n" +
"      min-width: 0;\n" +
"    }\n" +
"    .asset-card-title {\n" +
"      font-size: 13px;\n" +
"      font-weight: 700;\n" +
"      color: var(--text-main);\n" +
"      white-space: nowrap;\n" +
"      overflow: hidden;\n" +
"      text-overflow: ellipsis;\n" +
"    }\n" +
"    .asset-badge {\n" +
"      display: inline-block;\n" +
"      font-size: 10px;\n" +
"      font-weight: 700;\n" +
"      padding: 2px 6px;\n" +
"      border-radius: 4px;\n" +
"      margin-top: 3px;\n" +
"      text-transform: uppercase;\n" +
"    }\n" +
"    .asset-badge.obj { background: rgba(0,240,255,0.15); color: #00F0FF; border: 1px solid rgba(0,240,255,0.3); }\n" +
"    .asset-badge.glb { background: rgba(139,92,246,0.15); color: #8B5CF6; border: 1px solid rgba(139,92,246,0.3); }\n" +
"    .asset-badge.clip { background: rgba(16,185,129,0.15); color: #10B981; border: 1px solid rgba(16,185,129,0.3); }\n" +
"    .asset-card-specs {\n" +
"      font-size: 11px;\n" +
"      color: var(--text-muted);\n" +
"      line-height: 1.4;\n" +
"      background: rgba(0,0,0,0.2);\n" +
"      border-radius: 5px;\n" +
"      padding: 6px 8px;\n" +
"    }\n" +
"    .asset-card-actions {\n" +
"      display: flex;\n" +
"      gap: 6px;\n" +
"      flex-wrap: wrap;\n" +
"      margin-top: auto;\n" +
"    }\n" +
"    .btn-asset-act {\n" +
"      padding: 5px 10px;\n" +
"      font-size: 11px;\n" +
"      font-weight: 600;\n" +
"      border-radius: 5px;\n" +
"      border: 1px solid var(--border);\n" +
"      background: var(--bg-card);\n" +
"      color: var(--text-main);\n" +
"      cursor: pointer;\n" +
"      display: inline-flex;\n" +
"      align-items: center;\n" +
"      gap: 4px;\n" +
"      text-decoration: none;\n" +
"      transition: all 0.15s;\n" +
"    }\n" +
"    .btn-asset-act:hover {\n" +
"      border-color: var(--primary);\n" +
"      background: var(--bg-card-hover);\n" +
"      color: var(--primary);\n" +
"    }\n" +
"    .btn-asset-act.danger:hover {\n" +
"      border-color: #EF4444;\n" +
"      color: #EF4444;\n" +
"      background: rgba(239, 68, 68, 0.15);\n" +
"    }\n" +
"    .model-progress-bar {\n" +
"      height: 6px;\n" +
"      background: var(--bg-card);\n" +
"      border-radius: 3px;\n" +
"      overflow: hidden;\n" +
"      display: none;\n" +
"    }\n" +
"    .model-progress-fill {\n" +
"      height: 100%;\n" +
"      background: linear-gradient(90deg, #00F0FF, #8B5CF6);\n" +
"      width: 0%;\n" +
"      transition: width 0.1s linear;\n" +
"    }\n" +
"\n" +
"    /* Modal for OBJ Unit Selection */\n" +
"    .unit-modal-overlay {\n" +
"      position: fixed;\n" +
"      top: 0; left: 0; right: 0; bottom: 0;\n" +
"      background: rgba(0, 0, 0, 0.75);\n" +
"      backdrop-filter: blur(4px);\n" +
"      display: none;\n" +
"      align-items: center;\n" +
"      justify-content: center;\n" +
"      z-index: 200;\n" +
"      padding: 16px;\n" +
"    }\n" +
"    .unit-modal-dialog {\n" +
"      background: var(--bg-surface);\n" +
"      border: 1px solid var(--border);\n" +
"      border-radius: 12px;\n" +
"      width: 100%;\n" +
"      max-width: 440px;\n" +
"      box-shadow: 0 12px 40px rgba(0,0,0,0.9);\n" +
"      padding: 20px;\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      gap: 14px;\n" +
"    }\n" +
"    .unit-modal-title {\n" +
"      font-size: 15px;\n" +
"      font-weight: 700;\n" +
"      color: var(--primary);\n" +
"      display: flex;\n" +
"      align-items: center;\n" +
"      gap: 8px;\n" +
"    }\n" +
"    .unit-form-group {\n" +
"      display: flex;\n" +
"      flex-direction: column;\n" +
"      gap: 6px;\n" +
"    }\n" +
"    .unit-form-group label {\n" +
"      font-size: 12px;\n" +
"      color: var(--text-muted);\n" +
"    }\n" +
"    .unit-form-group input, .unit-form-group select {\n" +
"      background: var(--bg-card);\n" +
"      border: 1px solid var(--border);\n" +
"      border-radius: 6px;\n" +
"      color: var(--text-main);\n" +
"      padding: 8px 12px;\n" +
"      font-size: 13px;\n" +
"      outline: none;\n" +
"    }\n" +
"    .unit-form-group input:focus, .unit-form-group select:focus {\n" +
"      border-color: var(--primary);\n" +
"    }\n" +
"    .unit-modal-actions {\n" +
"      display: flex;\n" +
"      justify-content: flex-end;\n" +
"      gap: 10px;\n" +
"      margin-top: 6px;\n" +
"    }\n" +
"    .btn-modal-cancel {\n" +
"      padding: 8px 16px;\n" +
"      border-radius: 6px;\n" +
"      background: transparent;\n" +
"      border: 1px solid var(--border);\n" +
"      color: var(--text-muted);\n" +
"      cursor: pointer;\n" +
"    }\n" +
"    .btn-modal-confirm {\n" +
"      padding: 8px 18px;\n" +
"      border-radius: 6px;\n" +
"      background: var(--primary);\n" +
"      border: none;\n" +
"      color: #0B0E14;\n" +
"      font-weight: 700;\n" +
"      cursor: pointer;\n" +
"    }\n" +
"  </style>\n" +
"</head>\n");
    }

    private static void appendBodyHtml(StringBuilder sb) {
        sb.append("<body>\n" +
"  <header>\n" +
"    <div class=\"logo-box\">\n" +
"      <div class=\"logo-badge\">24H DVR</div>\n" +
"      <div class=\"logo-title\">ROBOT CAMERA · OUTPLAYED REPLAY</div>\n" +
"    </div>\n" +
"    <div class=\"header-status\">\n" +
"      <div class=\"stat-pill\">FPS: <span id=\"fpsVal\">0</span></div>\n" +
"      <div class=\"stat-pill\">TRỄ: <span id=\"latVal\">~25ms</span></div>\n" +
"      <div class=\"stat-pill\">TÍCH LŨY: <span id=\"bufCount\">0s</span></div>\n" +
"    </div>\n" +
"  </header>\n" +
"\n" +
"  <main>\n" +
"    <div class=\"viewport-card\" id=\"viewportCard\">\n" +
"      <canvas id=\"mainCanvas\" width=\"1280\" height=\"720\"></canvas>\n" +
"      <div class=\"viewport-overlay\">\n" +
"        <div class=\"live-indicator\" id=\"liveBadge\">\n" +
"          <div class=\"live-dot\" id=\"liveDot\"></div>\n" +
"          <span id=\"liveText\">TRỰC TIẾP</span>\n" +
"        </div>\n" +
"      </div>\n" +
"      <div class=\"flash-shutter\" id=\"flashShutter\"></div>\n" +
"      \n" +
"      <!-- Standby Box with Auto-reconnect radar -->\n" +
"      <div class=\"standby-box\" id=\"standbyBox\">\n" +
"        <div class=\"radar-spinner\"></div>\n" +
"        <h2>ĐANG TỰ ĐỘNG DÒ TÍN HIỆU CAMERA...</h2>\n" +
"        <p>Hệ thống đang kết nối luồng thời gian thực từ robot. Khi bạn <strong>bật camera</strong> hoặc bấm <strong>bắt đầu quay</strong> trên robot, video sẽ tự động hiển thị ngay lập tức.</p>\n" +
"        <div class=\"standby-hint\">⚡ Tự động nhận diện thời gian thực — KHÔNG CẦN BẤM F5</div>\n" +
"      </div>\n" +
"    </div>\n" +
"\n" +
"    <div class=\"controls-deck\">\n" +
"      <!-- 24-Hour Timeline Scrubber -->\n" +
"      <div class=\"timeline-container\">\n" +
"        <div class=\"timeline-header\">\n" +
"          <div>Vị trí: <strong id=\"timeCurrent\" style=\"color:#FFF;\">00:00:00</strong></div>\n" +
"          <div id=\"timeStatus\" style=\"color: #00F0FF; font-weight:700;\">ĐANG PHÁT LIVE</div>\n" +
"          <div class=\"zoom-group\">\n" +
"            <button class=\"btn-zoom active\" id=\"zoom24h\" title=\"Thanh tiến trình 24 tiếng\">24 Giờ</button>\n" +
"            <button class=\"btn-zoom\" id=\"zoom1h\" title=\"Phóng to 1 giờ gần nhất\">1 Giờ</button>\n" +
"            <button class=\"btn-zoom\" id=\"zoom10m\" title=\"Phóng to 10 phút gần nhất\">10 Phút</button>\n" +
"            <span style=\"margin-left:8px;\">Tổng: <strong id=\"timeDuration\">24:00:00</strong></span>\n" +
"          </div>\n" +
"        </div>\n" +
"\n" +
"        <div class=\"timeline-track\" id=\"timelineTrack\">\n" +
"          <div class=\"timeline-recorded-bar\" id=\"recordedBar\"></div>\n" +
"          <div class=\"timeline-trim-region\" id=\"trimRegion\"></div>\n" +
"          <div class=\"timeline-playhead\" id=\"playhead\"></div>\n" +
"        </div>\n" +
"\n" +
"        <div class=\"timeline-ruler\" id=\"timelineRuler\">\n" +
"          <span>00:00:00</span>\n" +
"          <span>04:00:00</span>\n" +
"          <span>08:00:00</span>\n" +
"          <span>12:00:00</span>\n" +
"          <span>16:00:00</span>\n" +
"          <span>20:00:00</span>\n" +
"          <span>24:00:00</span>\n" +
"        </div>\n" +
"      </div>\n" +
"\n" +
"      <!-- Progress bar khi đang đóng gói video -->\n" +
"      <div class=\"export-progress-bar\" id=\"exportProgress\">\n" +
"        <div class=\"export-progress-fill\" id=\"exportFill\"></div>\n" +
"      </div>\n" +
"\n" +
"      <!-- Controls Row -->\n" +
"      <div class=\"control-row\">\n" +
"        <!-- Left: Playback controls -->\n" +
"        <div class=\"ctrl-group\">\n" +
"          <button id=\"btnPlayPause\">⏸ Dừng</button>\n" +
"          <button id=\"btnBack2s\" title=\"Lùi 2 giây\">⏪ -2s</button>\n" +
"          <button id=\"btnFwd2s\" title=\"Tiến 2 giây\">⏩ +2s</button>\n" +
"          <select id=\"selSpeed\">\n" +
"            <option value=\"0.5\">0.5x</option>\n" +
"            <option value=\"1\" selected>1.0x</option>\n" +
"            <option value=\"2\">2.0x</option>\n" +
"          </select>\n" +
"        </div>\n" +
"\n" +
"        <!-- Center: Live Snap Button -->\n" +
"        <div class=\"ctrl-group\">\n" +
"          <button class=\"btn-live\" id=\"btnLive\">\n" +
"            <span class=\"live-dot\"></span>\n" +
"            <span id=\"btnLiveText\">● VỀ LIVE (0ms)</span>\n" +
"          </button>\n" +
"        </div>\n" +
"\n" +
"        <!-- Right: Trimming & Quick Clip buttons -->\n" +
"        <div class=\"ctrl-group\">\n" +
"          <button id=\"btnSetIn\" title=\"Đặt mốc bắt đầu đoạn cắt\">[ Điểm Đầu</button>\n" +
"          <button id=\"btnSetOut\" title=\"Đặt mốc kết thúc đoạn cắt\">Điểm Cuối ]</button>\n" +
"          <button class=\"btn-clip-action\" id=\"btnCreateClip\" title=\"Tạo clip từ điểm đầu đến điểm cuối\">✂️ Tạo Đoạn Cắt</button>\n" +
"          <button class=\"btn-clip-action\" id=\"btnQuickClip30\" title=\"Lấy nhanh 30 giây vừa qua\">⚡ Cắt 30s Vừa Qua</button>\n" +
"          <button id=\"btnSnapshot\" title=\"Chụp ảnh frame đang xem\">📸 Chụp</button>\n" +
"          <button id=\"btnDownloadFull\" title=\"Tải MP4 gốc từ máy xe\">💾 MP4 Gốc</button>\n" +
"          <button class=\"pc-only-3d btn-hub-action primary\" id=\"btnBarImportObj\" type=\"button\" style=\"font-size:12px; padding:6px 12px;\" title=\"Chọn file .obj kèm .mtl và textures (Không nhận .glb)\"><span>🧊</span> Nhập Mô hình 3D (.OBJ)</button>\n" +
"          <button class=\"pc-only-3d btn-hub-action glb\" id=\"btnBarImportGlb\" type=\"button\" style=\"font-size:12px; padding:6px 12px;\" title=\"Chỉ nhận file .glb hợp lệ (glTF 2.0 Binary)\"><span>🌐</span> Nhập File GLB (.GLB)</button>\n" +
"          <button id=\"btnFullscreen\" title=\"Toàn màn hình\">⛶</button>\n" +
"        </div>\n" +
"      </div>\n" +
"    </div>\n" +
"\n" +
"    <!-- Unified Hub Section (Models 3D & Video Clips) -->\n" +
"    <div class=\"unified-hub-section\" id=\"unifiedHubSection\">\n" +
"      <div class=\"unified-hub-header\">\n" +
"        <div>\n" +
"          <div class=\"unified-hub-title\">\n" +
"            <span>📦</span>\n" +
"            <span>DANH SÁCH TÀI NGUYÊN TỔNG HỢP (MÔ HÌNH 3D & ĐOẠN CẮT)</span>\n" +
"          </div>\n" +
"          <div class=\"unified-hub-sub\">Tích hợp 3 danh sách tài nguyên: Đoạn cắt Video Clips, Mô hình 3D (.OBJ) và File GLB — Hỗ trợ đầy đủ Xem lại / Xem 3D, Tải lên (Upload) & Tải về (Download) trực tiếp</div>\n" +
"        </div>\n" +
"        <div class=\"unified-hub-actions\">\n" +
"          <input type=\"file\" id=\"inputObjFiles\" multiple accept=\".obj,.mtl,.png,.jpg,.jpeg,.webp,.bmp\" style=\"display:none;\">\n" +
"          <input type=\"file\" id=\"inputGlbFile\" accept=\".glb\" style=\"display:none;\">\n" +
"          <button class=\"btn-hub-action\" id=\"btnRefreshDb\" type=\"button\" title=\"Đồng bộ lại danh sách mô hình từ Database Global\">\n" +
"            <span>🔄</span> Làm mới DB\n" +
"          </button>\n" +
"          <button class=\"btn-hub-action primary pc-only-3d\" id=\"btnImportObj\" type=\"button\" title=\"Chọn file .obj kèm .mtl và textures (Không nhận .glb)\">\n" +
"            <span>🧊</span> Nhập Mô hình 3D (.OBJ)\n" +
"          </button>\n" +
"          <button class=\"btn-hub-action glb pc-only-3d\" id=\"btnImportGlb\" type=\"button\" title=\"Chỉ nhận file .glb hợp lệ (glTF 2.0 Binary)\">\n" +
"            <span>🌐</span> Nhập File GLB (.GLB)\n" +
"          </button>\n" +
"        </div>\n" +
"      </div>\n" +
"      <div class=\"model-progress-bar\" id=\"modelProgress\">\n" +
"        <div class=\"model-progress-fill\" id=\"modelFill\"></div>\n" +
"      </div>\n" +
"      <div class=\"unified-tab-bar\">\n" +
"        <button class=\"hub-tab active\" id=\"tabAll\" type=\"button\">Tất cả (<span id=\"countAll\">0</span>)</button>\n" +
"        <button class=\"hub-tab pc-only-3d\" id=\"tabObj\" type=\"button\">🧊 Mô hình OBJ (<span id=\"countObj\">0</span>)</button>\n" +
"        <button class=\"hub-tab pc-only-3d\" id=\"tabGlb\" type=\"button\">🌐 File GLB (<span id=\"countGlb\">0</span>)</button>\n" +
"        <button class=\"hub-tab\" id=\"tabClips\" type=\"button\">🎬 Đoạn cắt Video (<span id=\"countClips\">0</span>)</button>\n" +
"      </div>\n" +
"      <div class=\"hub-grid\" id=\"unifiedAssetGrid\">\n" +
"        <div class=\"clip-empty\" style=\"grid-column: 1/-1;\">Đang tải danh sách tài nguyên...</div>\n" +
"      </div>\n" +
"    </div>\n" +
"    <div class=\"unit-modal-overlay pc-only-3d\" id=\"unitModal\">\n" +
"      <div class=\"unit-modal-dialog\">\n" +
"        <div class=\"unit-modal-title\">\n" +
"          <span>⚙️</span>\n" +
"          <span>CẤU HÌNH ĐƠN VỊ ĐẦU VÀO MÔ HÌNH OBJ</span>\n" +
"        </div>\n" +
"        <div style=\"font-size:12px; color:var(--text-muted); line-height:1.4;\">\n" +
"          Xác nhận đơn vị trong phần mềm thiết kế để hệ thống tự động quy đổi kích thước sang <strong>Mét (m)</strong> chuẩn trong Unity / ManorAI:\n" +
"        </div>\n" +
"        <div class=\"unit-form-group\">\n" +
"          <label>Tên mô hình phòng:</label>\n" +
"          <input type=\"text\" id=\"objModelNameInput\" placeholder=\"Ví dụ: Phòng Khách, Căn Hộ...\">\n" +
"        </div>\n" +
"        <div class=\"unit-form-group\">\n" +
"          <label>Đơn vị gốc trong file thiết kế:</label>\n" +
"          <select id=\"objUnitSelect\">\n" +
"            <option value=\"m\" selected>Mét (m) - Hệ số 1.0 (Giữ nguyên)</option>\n" +
"            <option value=\"cm\">Centimet (cm) - Hệ số 0.01 (Thu nhỏ 100 lần)</option>\n" +
"            <option value=\"mm\">Milimet (mm) - Hệ số 0.001 (Thu nhỏ 1000 lần)</option>\n" +
"            <option value=\"in\">Inch (in) - Hệ số 0.0254</option>\n" +
"          </select>\n" +
"        </div>\n" +
"        <div class=\"unit-modal-actions\">\n" +
"          <button class=\"btn-modal-cancel\" id=\"btnCancelObjModal\" type=\"button\">Hủy</button>\n" +
"          <button class=\"btn-modal-confirm\" id=\"btnConfirmObjUpload\" type=\"button\">Xác nhận & Tải lên</button>\n" +
"        </div>\n" +
"      </div>\n" +
"    </div>\n" +
"  </main>\n" +
"\n" +
"  <div id=\"toast\">Thông báo</div>\n" +
"\n" +
"  <!-- Embedded fix-webm-duration to make clips seekable without LIVE icon -->\n");
    }

    private static void appendFixWebmScript(StringBuilder sb) {
        sb.append("  <script>\n" +
"/**\n" +
" * Minified by jsDelivr using Terser v5.37.0.\n" +
" * Original file: /npm/fix-webm-duration@1.0.6/fix-webm-duration.js\n" +
" *\n" +
" * Do NOT use SRI with dynamically generated files! More information: https://www.jsdelivr.com/using-sri-with-dynamic-files\n" +
" */\n" +
"!function(e,t){\"function\"==typeof define&&define.amd?define(t):\"undefined\"!=typeof module&&module.exports?module.exports=t():window.ysFixWebmDuration=t()}(0,(function(){var e={172351395:{name:\"EBML\",type:\"Container\"},646:{name:\"EBMLVersion\",type:\"Uint\"},759:{name:\"EBMLReadVersion\",type:\"Uint\"},754:{name:\"EBMLMaxIDLength\",type:\"Uint\"},755:{name:\"EBMLMaxSizeLength\",type:\"Uint\"},642:{name:\"DocType\",type:\"String\"},647:{name:\"DocTypeVersion\",type:\"Uint\"},645:{name:\"DocTypeReadVersion\",type:\"Uint\"},108:{name:\"Void\",type:\"Binary\"},63:{name:\"CRC-32\",type:\"Binary\"},190023271:{name:\"SignatureSlot\",type:\"Container\"},16010:{name:\"SignatureAlgo\",type:\"Uint\"},16026:{name:\"SignatureHash\",type:\"Uint\"},16037:{name:\"SignaturePublicKey\",type:\"Binary\"},16053:{name:\"Signature\",type:\"Binary\"},15963:{name:\"SignatureElements\",type:\"Container\"},15995:{name:\"SignatureElementList\",type:\"Container\"},9522:{name:\"SignedElement\",type:\"Binary\"},139690087:{name:\"Segment\",type:\"Container\"},21863284:{name:\"SeekHead\",type:\"Container\"},3515:{name:\"Seek\",type:\"Container\"},5035:{name:\"SeekID\",type:\"Binary\"},5036:{name:\"SeekPosition\",type:\"Uint\"},88713574:{name:\"Info\",type:\"Container\"},13220:{name:\"SegmentUID\",type:\"Binary\"},13188:{name:\"SegmentFilename\",type:\"String\"},1882403:{name:\"PrevUID\",type:\"Binary\"},1868715:{name:\"PrevFilename\",type:\"String\"},2013475:{name:\"NextUID\",type:\"Binary\"},1999803:{name:\"NextFilename\",type:\"String\"},1092:{name:\"SegmentFamily\",type:\"Binary\"},10532:{name:\"ChapterTranslate\",type:\"Container\"},10748:{name:\"ChapterTranslateEditionUID\",type:\"Uint\"},10687:{name:\"ChapterTranslateCodec\",type:\"Uint\"},10661:{name:\"ChapterTranslateID\",type:\"Binary\"},710577:{name:\"TimecodeScale\",type:\"Uint\"},1161:{name:\"Duration\",type:\"Float\"},1121:{name:\"DateUTC\",type:\"Date\"},15273:{name:\"Title\",type:\"String\"},3456:{name:\"MuxingApp\",type:\"String\"},5953:{name:\"WritingApp\",type:\"String\"},103:{name:\"Timecode\",type:\"Uint\"},6228:{name:\"SilentTracks\",type:\"Container\"},6359:{name:\"SilentTrackNumber\",type:\"Uint\"},39:{name:\"Position\",type:\"Uint\"},43:{name:\"PrevSize\",type:\"Uint\"},35:{name:\"SimpleBlock\",type:\"Binary\"},32:{name:\"BlockGroup\",type:\"Container\"},33:{name:\"Block\",type:\"Binary\"},34:{name:\"BlockVirtual\",type:\"Binary\"},13729:{name:\"BlockAdditions\",type:\"Container\"},38:{name:\"BlockMore\",type:\"Container\"},110:{name:\"BlockAddID\",type:\"Uint\"},37:{name:\"BlockAdditional\",type:\"Binary\"},27:{name:\"BlockDuration\",type:\"Uint\"},122:{name:\"ReferencePriority\",type:\"Uint\"},123:{name:\"ReferenceBlock\",type:\"Int\"},125:{name:\"ReferenceVirtual\",type:\"Int\"},36:{name:\"CodecState\",type:\"Binary\"},13730:{name:\"DiscardPadding\",type:\"Int\"},14:{name:\"Slices\",type:\"Container\"},104:{name:\"TimeSlice\",type:\"Container\"},76:{name:\"LaceNumber\",type:\"Uint\"},77:{name:\"FrameNumber\",type:\"Uint\"},75:{name:\"BlockAdditionID\",type:\"Uint\"},78:{name:\"Delay\",type:\"Uint\"},79:{name:\"SliceDuration\",type:\"Uint\"},72:{name:\"ReferenceFrame\",type:\"Container\"},73:{name:\"ReferenceOffset\",type:\"Uint\"},74:{name:\"ReferenceTimeCode\",type:\"Uint\"},47:{name:\"EncryptedBlock\",type:\"Binary\"},106212971:{name:\"Tracks\",type:\"Container\"},46:{name:\"TrackEntry\",type:\"Container\"},87:{name:\"TrackNumber\",type:\"Uint\"},13253:{name:\"TrackUID\",type:\"Uint\"},3:{name:\"TrackType\",type:\"Uint\"},57:{name:\"FlagEnabled\",type:\"Uint\"},8:{name:\"FlagDefault\",type:\"Uint\"},5546:{name:\"FlagForced\",type:\"Uint\"},28:{name:\"FlagLacing\",type:\"Uint\"},11751:{name:\"MinCache\",type:\"Uint\"},11768:{name:\"MaxCache\",type:\"Uint\"},254851:{name:\"DefaultDuration\",type:\"Uint\"},216698:{name:\"DefaultDecodedFieldDuration\",type:\"Uint\"},209231:{name:\"TrackTimecodeScale\",type:\"Float\"},4991:{name:\"TrackOffset\",type:\"Int\"},5614:{name:\"MaxBlockAdditionID\",type:\"Uint\"},4974:{name:\"Name\",type:\"String\"},177564:{name:\"Language\",type:\"String\"},6:{name:\"CodecID\",type:\"String\"},9122:{name:\"CodecPrivate\",type:\"Binary\"},362120:{name:\"CodecName\",type:\"String\"},13382:{name:\"AttachmentLink\",type:\"Uint\"},1742487:{name:\"CodecSettings\",type:\"String\"},1785920:{name:\"CodecInfoURL\",type:\"String\"},438848:{name:\"CodecDownloadURL\",type:\"String\"},42:{name:\"CodecDecodeAll\",type:\"Uint\"},12203:{name:\"TrackOverlay\",type:\"Uint\"},5802:{name:\"CodecDelay\",type:\"Uint\"},5819:{name:\"SeekPreRoll\",type:\"Uint\"},9764:{name:\"TrackTranslate\",type:\"Container\"},9980:{name:\"TrackTranslateEditionUID\",type:\"Uint\"},9919:{name:\"TrackTranslateCodec\",type:\"Uint\"},9893:{name:\"TrackTranslateTrackID\",type:\"Binary\"},96:{name:\"Video\",type:\"Container\"},26:{name:\"FlagInterlaced\",type:\"Uint\"},5048:{name:\"StereoMode\",type:\"Uint\"},5056:{name:\"AlphaMode\",type:\"Uint\"},5049:{name:\"OldStereoMode\",type:\"Uint\"},48:{name:\"PixelWidth\",type:\"Uint\"},58:{name:\"PixelHeight\",type:\"Uint\"},5290:{name:\"PixelCropBottom\",type:\"Uint\"},5307:{name:\"PixelCropTop\",type:\"Uint\"},5324:{name:\"PixelCropLeft\",type:\"Uint\"},5341:{name:\"PixelCropRight\",type:\"Uint\"},5296:{name:\"DisplayWidth\",type:\"Uint\"},5306:{name:\"DisplayHeight\",type:\"Uint\"},5298:{name:\"DisplayUnit\",type:\"Uint\"},5299:{name:\"AspectRatioType\",type:\"Uint\"},963876:{name:\"ColourSpace\",type:\"Binary\"},1029411:{name:\"GammaValue\",type:\"Float\"},230371:{name:\"FrameRate\",type:\"Float\"},97:{name:\"Audio\",type:\"Container\"},53:{name:\"SamplingFrequency\",type:\"Float\"},14517:{name:\"OutputSamplingFrequency\",type:\"Float\"},31:{name:\"Channels\",type:\"Uint\"},15739:{name:\"ChannelPositions\",type:\"Binary\"},8804:{name:\"BitDepth\",type:\"Uint\"},98:{name:\"TrackOperation\",type:\"Container\"},99:{name:\"TrackCombinePlanes\",type:\"Container\"},100:{name:\"TrackPlane\",type:\"Container\"},101:{name:\"TrackPlaneUID\",type:\"Uint\"},102:{name:\"TrackPlaneType\",type:\"Uint\"},105:{name:\"TrackJoinBlocks\",type:\"Container\"},109:{name:\"TrackJoinUID\",type:\"Uint\"},64:{name:\"TrickTrackUID\",type:\"Uint\"},65:{name:\"TrickTrackSegmentUID\",type:\"Binary\"},70:{name:\"TrickTrackFlag\",type:\"Uint\"},71:{name:\"TrickMasterTrackUID\",type:\"Uint\"},68:{name:\"TrickMasterTrackSegmentUID\",type:\"Binary\"},11648:{name:\"ContentEncodings\",type:\"Container\"},8768:{name:\"ContentEncoding\",type:\"Container\"},4145:{name:\"ContentEncodingOrder\",type:\"Uint\"},4146:{name:\"ContentEncodingScope\",type:\"Uint\"},4147:{name:\"ContentEncodingType\",type:\"Uint\"},4148:{name:\"ContentCompression\",type:\"Container\"},596:{name:\"ContentCompAlgo\",type:\"Uint\"},597:{name:\"ContentCompSettings\",type:\"Binary\"},4149:{name:\"ContentEncryption\",type:\"Container\"},2017:{name:\"ContentEncAlgo\",type:\"Uint\"},2018:{name:\"ContentEncKeyID\",type:\"Binary\"},2019:{name:\"ContentSignature\",type:\"Binary\"},2020:{name:\"ContentSigKeyID\",type:\"Binary\"},2021:{name:\"ContentSigAlgo\",type:\"Uint\"},2022:{name:\"ContentSigHashAlgo\",type:\"Uint\"},206814059:{name:\"Cues\",type:\"Container\"},59:{name:\"CuePoint\",type:\"Container\"},51:{name:\"CueTime\",type:\"Uint\"},55:{name:\"CueTrackPositions\",type:\"Container\"},119:{name:\"CueTrack\",type:\"Uint\"},113:{name:\"CueClusterPosition\",type:\"Uint\"},112:{name:\"CueRelativePosition\",type:\"Uint\"},50:{name:\"CueDuration\",type:\"Uint\"},4984:{name:\"CueBlockNumber\",type:\"Uint\"},106:{name:\"CueCodecState\",type:\"Uint\"},91:{name:\"CueReference\",type:\"Container\"},22:{name:\"CueRefTime\",type:\"Uint\"},23:{name:\"CueRefCluster\",type:\"Uint\"},4959:{name:\"CueRefNumber\",type:\"Uint\"},107:{name:\"CueRefCodecState\",type:\"Uint\"},155296873:{name:\"Attachments\",type:\"Container\"},8615:{name:\"AttachedFile\",type:\"Container\"},1662:{name:\"FileDescription\",type:\"String\"},1646:{name:\"FileName\",type:\"String\"},1632:{name:\"FileMimeType\",type:\"String\"},1628:{name:\"FileData\",type:\"Binary\"},1710:{name:\"FileUID\",type:\"Uint\"},1653:{name:\"FileReferral\",type:\"Binary\"},1633:{name:\"FileUsedStartTime\",type:\"Uint\"},1634:{name:\"FileUsedEndTime\",type:\"Uint\"},4433776:{name:\"Chapters\",type:\"Container\"},1465:{name:\"EditionEntry\",type:\"Container\"},1468:{name:\"EditionUID\",type:\"Uint\"},1469:{name:\"EditionFlagHidden\",type:\"Uint\"},1499:{name:\"EditionFlagDefault\",type:\"Uint\"},1501:{name:\"EditionFlagOrdered\",type:\"Uint\"},54:{name:\"ChapterAtom\",type:\"Container\"},13252:{name:\"ChapterUID\",type:\"Uint\"},5716:{name:\"ChapterStringUID\",type:\"String\"},17:{name:\"ChapterTimeStart\",type:\"Uint\"},18:{name:\"ChapterTimeEnd\",type:\"Uint\"},24:{name:\"ChapterFlagHidden\",type:\"Uint\"},1432:{name:\"ChapterFlagEnabled\",type:\"Uint\"},11879:{name:\"ChapterSegmentUID\",type:\"Binary\"},11964:{name:\"ChapterSegmentEditionUID\",type:\"Uint\"},9155:{name:\"ChapterPhysicalEquiv\",type:\"Uint\"},15:{name:\"ChapterTrack\",type:\"Container\"},9:{name:\"ChapterTrackNumber\",type:\"Uint\"},0:{name:\"ChapterDisplay\",type:\"Container\"},5:{name:\"ChapString\",type:\"String\"},892:{name:\"ChapLanguage\",type:\"String\"},894:{name:\"ChapCountry\",type:\"String\"},10564:{name:\"ChapProcess\",type:\"Container\"},10581:{name:\"ChapProcessCodecID\",type:\"Uint\"},1293:{name:\"ChapProcessPrivate\",type:\"Binary\"},10513:{name:\"ChapProcessCommand\",type:\"Container\"},10530:{name:\"ChapProcessTime\",type:\"Uint\"},10547:{name:\"ChapProcessData\",type:\"Binary\"},39109479:{name:\"Tags\",type:\"Container\"},13171:{name:\"Tag\",type:\"Container\"},9152:{name:\"Targets\",type:\"Container\"},10442:{name:\"TargetTypeValue\",type:\"Uint\"},9162:{name:\"TargetType\",type:\"String\"},9157:{name:\"TagTrackUID\",type:\"Uint\"},9161:{name:\"TagEditionUID\",type:\"Uint\"},9156:{name:\"TagChapterUID\",type:\"Uint\"},9158:{name:\"TagAttachmentUID\",type:\"Uint\"},10184:{name:\"SimpleTag\",type:\"Container\"},1443:{name:\"TagName\",type:\"String\"},1146:{name:\"TagLanguage\",type:\"String\"},1156:{name:\"TagDefault\",type:\"Uint\"},1159:{name:\"TagString\",type:\"String\"},1157:{name:\"TagBinary\",type:\"Binary\"}};function t(e,t){e.prototype=Object.create(t.prototype),e.prototype.constructor=e}function n(e,t){this.name=e||\"Unknown\",this.type=t||\"Unknown\"}function a(e,t){n.call(this,e,t||\"Uint\")}function i(e){return e.length%2==1?\"0\"+e:e}function r(e,t){n.call(this,e,t||\"Float\")}function o(e,t){n.call(this,e,t||\"Container\")}function p(e){o.call(this,\"File\",\"File\"),this.setSource(e)}function y(e,t,n,a){if(\"object\"==typeof n&&(a=n,n=void 0),!n)return new Promise((function(n){y(e,t,n,a)}));try{var i=new FileReader;i.onloadend=function(){try{var r=new p(new Uint8Array(i.result));r.fixDuration(t,a)&&(e=r.toBlob(e.type))}catch(e){}n(e)},i.readAsArrayBuffer(e)}catch(t){n(e)}}return n.prototype.updateBySource=function(){},n.prototype.setSource=function(e){this.source=e,this.updateBySource()},n.prototype.updateByData=function(){},n.prototype.setData=function(e){this.data=e,this.updateByData()},t(a,n),a.prototype.updateBySource=function(){this.data=\"\";for(var e=0;e<this.source.length;e++){var t=this.source[e].toString(16);this.data+=i(t)}},a.prototype.updateByData=function(){var e=this.data.length/2;this.source=new Uint8Array(e);for(var t=0;t<e;t++){var n=this.data.substr(2*t,2);this.source[t]=parseInt(n,16)}},a.prototype.getValue=function(){return parseInt(this.data,16)},a.prototype.setValue=function(e){this.setData(i(e.toString(16)))},t(r,n),r.prototype.getFloatArrayType=function(){return this.source&&4===this.source.length?Float32Array:Float64Array},r.prototype.updateBySource=function(){var e=this.source.reverse(),t=new(this.getFloatArrayType())(e.buffer);this.data=t[0]},r.prototype.updateByData=function(){var e=new(this.getFloatArrayType())([this.data]),t=new Uint8Array(e.buffer);this.source=t.reverse()},r.prototype.getValue=function(){return this.data},r.prototype.setValue=function(e){this.setData(e)},t(o,n),o.prototype.readByte=function(){return this.source[this.offset++]},o.prototype.readUint=function(){for(var e=this.readByte(),t=8-e.toString(2).length,n=e-(1<<7-t),a=0;a<t;a++)n*=256,n+=this.readByte();return n},o.prototype.updateBySource=function(){for(this.data=[],this.offset=0;this.offset<this.source.length;this.offset=p){var t=this.readUint(),i=this.readUint(),p=Math.min(this.offset+i,this.source.length),y=this.source.slice(this.offset,p),m=e[t]||{name:\"Unknown\",type:\"Unknown\"},s=n;switch(m.type){case\"Container\":s=o;break;case\"Uint\":s=a;break;case\"Float\":s=r}var c=new s(m.name,m.type);c.setSource(y),this.data.push({id:t,idHex:t.toString(16),data:c})}},o.prototype.writeUint=function(e,t){for(var n=1,a=128;e>=a&&n<8;n++,a*=128);if(!t)for(var i=a+e,r=n-1;r>=0;r--){var o=i%256;this.source[this.offset+r]=o,i=(i-o)/256}this.offset+=n},o.prototype.writeSections=function(e){this.offset=0;for(var t=0;t<this.data.length;t++){var n=this.data[t],a=n.data.source,i=a.length;this.writeUint(n.id,e),this.writeUint(i,e),e||this.source.set(a,this.offset),this.offset+=i}return this.offset},o.prototype.updateByData=function(){var e=this.writeSections(\"draft\");this.source=new Uint8Array(e),this.writeSections()},o.prototype.getSectionById=function(e){for(var t=0;t<this.data.length;t++){var n=this.data[t];if(n.id===e)return n.data}return null},t(p,o),p.prototype.fixDuration=function(e,t){var n=t&&t.logger;void 0===n?n=function(e){console.log(e)}:n||(n=function(){});var a=this.getSectionById(139690087);if(!a)return n(\"[fix-webm-duration] Segment section is missing\"),!1;var i=a.getSectionById(88713574);if(!i)return n(\"[fix-webm-duration] Info section is missing\"),!1;var o=i.getSectionById(710577);if(!o)return n(\"[fix-webm-duration] TimecodeScale section is missing\"),!1;var p=i.getSectionById(1161);if(p){if(!(p.getValue()<=0))return n(`[fix-webm-duration] Duration section is present, and the value is ${p.getValue()}`),!1;n(`[fix-webm-duration] Duration section is present, but the value is ${p.getValue()}`),p.setValue(e)}else n(\"[fix-webm-duration] Duration section is missing\"),(p=new r(\"Duration\",\"Float\")).setValue(e),i.data.push({id:1161,data:p});return o.setValue(1e6),i.updateByData(),a.updateByData(),this.updateByData(),!0},p.prototype.toBlob=function(e){return new Blob([this.source.buffer],{type:e||\"video/webm\"})},y.default=y,y}));\n" +
"  </script>\n");
    }

    private static void appendAppScript(StringBuilder sb) {
        sb.append("  <script>\n" +
"    const canvas = document.getElementById('mainCanvas');\n" +
"    const ctx = canvas.getContext('2d');\n" +
"    const standbyBox = document.getElementById('standbyBox');\n" +
"    const liveDot = document.getElementById('liveDot');\n" +
"    const liveText = document.getElementById('liveText');\n" +
"    const btnLive = document.getElementById('btnLive');\n" +
"    const btnLiveText = document.getElementById('btnLiveText');\n" +
"    const btnPlayPause = document.getElementById('btnPlayPause');\n" +
"    const timeCurrent = document.getElementById('timeCurrent');\n" +
"    const timeStatus = document.getElementById('timeStatus');\n" +
"    const timeDuration = document.getElementById('timeDuration');\n" +
"    const bufCount = document.getElementById('bufCount');\n" +
"    const fpsVal = document.getElementById('fpsVal');\n" +
"    const timelineTrack = document.getElementById('timelineTrack');\n" +
"    const playhead = document.getElementById('playhead');\n" +
"    const recordedBar = document.getElementById('recordedBar');\n" +
"    const trimRegion = document.getElementById('trimRegion');\n" +
"    const unifiedAssetGrid = document.getElementById('unifiedAssetGrid');\n" +
"    const clipsGrid = unifiedAssetGrid;\n" +
"    const clipsCount = document.getElementById('clipsCount');\n" +
"    const countAll = document.getElementById('countAll');\n" +
"    const countObj = document.getElementById('countObj');\n" +
"    const countGlb = document.getElementById('countGlb');\n" +
"    const countClips = document.getElementById('countClips');\n" +
"    const tabAll = document.getElementById('tabAll');\n" +
"    const tabObj = document.getElementById('tabObj');\n" +
"    const tabGlb = document.getElementById('tabGlb');\n" +
"    const tabClips = document.getElementById('tabClips');\n" +
"    let savedModels = [];\n" +
"    let activeFilter = 'all';\n" +
"    const exportProgress = document.getElementById('exportProgress');\n" +
"    const exportFill = document.getElementById('exportFill');\n" +
"\n" +
"    // DVR 24-HOUR BUFFER ENGINE\n" +
"    // Tổng thời lượng hiển thị: 24 tiếng (86,400 giây)\n" +
"    const TOTAL_TIMELINE_MS = 24 * 3600 * 1000;\n" +
"    let sessionStartMs = Date.now();\n" +
"\n" +
"    // Lưu trữ đa tầng:\n" +
"    // 1. activeFrames: Các frame gần nhất (mượt mà 30fps)\n" +
"    // 2. archiveFrames: Lưu các frame theo từng giây (mỗi giây 1 frame) kéo dài tới 24 tiếng\n" +
"    const MAX_ACTIVE_FRAMES = 1200; // ~40s ở 30fps cho tua tức thì\n" +
"    const activeFrames = [];\n" +
"    const archiveFrames = [];\n" +
"    let lastArchiveSec = -1;\n" +
"\n" +
"    let isLive = true;\n" +
"    let isPlaying = true;\n" +
"    let playbackTimestamp = 0;\n" +
"    let playbackSpeed = 1.0;\n" +
"    let currentBitmap = null;\n" +
"\n" +
"    let zoomMode = '24h'; // '24h', '1h', '10m'\n" +
"\n" +
"    // Cắt đoạn (Trim Times in absolute MS)\n" +
"    let trimStartTimeMs = null;\n" +
"    let trimEndTimeMs = null;\n" +
"    const savedClips = [];\n" +
"\n" +
"    let lastFrameReceivedTime = 0;\n" +
"    let fpsCounter = 0;\n" +
"    let lastFpsCalc = performance.now();\n" +
"\n" +
"    function showToast(msg) {\n" +
"      const t = document.getElementById('toast');\n" +
"      t.textContent = msg;\n" +
"      t.className = 'show';\n" +
"      clearTimeout(t._tm);\n" +
"      t._tm = setTimeout(() => { t.className = ''; }, 3200);\n" +
"    }\n" +
"\n" +
"    function formatHms(ms) {\n" +
"      if (ms < 0) ms = 0;\n" +
"      const totalSec = Math.floor(ms / 1000);\n" +
"      const h = Math.floor(totalSec / 3600);\n" +
"      const m = Math.floor((totalSec % 3600) / 60);\n" +
"      const s = totalSec % 60;\n" +
"      return String(h).padStart(2,'0') + ':' + String(m).padStart(2,'0') + ':' + String(s).padStart(2,'0');\n" +
"    }\n" +
"\n" +
"    // Render ảnh lên Canvas\n" +
"    function renderBitmap(bmp) {\n" +
"      if (!bmp) return;\n" +
"      currentBitmap = bmp;\n" +
"      if (canvas.width !== bmp.width || canvas.height !== bmp.height) {\n" +
"        canvas.width = bmp.width;\n" +
"        canvas.height = bmp.height;\n" +
"      }\n" +
"      ctx.drawImage(bmp, 0, 0);\n" +
"    }\n" +
"\n" +
"    // Tìm frame gần nhất với mốc thời gian targetMs\n" +
"    async function getFrameAtTimestamp(targetMs) {\n" +
"      // 1. Tìm trong activeFrames trước\n" +
"      for (let i = activeFrames.length - 1; i >= 0; i--) {\n" +
"        if (Math.abs(activeFrames[i].timestamp - targetMs) < 150) {\n" +
"          return activeFrames[i].bitmap;\n" +
"        }\n" +
"      }\n" +
"      // 2. Tìm trong archiveFrames\n" +
"      let closest = null;\n" +
"      let minDiff = Infinity;\n" +
"      for (const item of archiveFrames) {\n" +
"        const diff = Math.abs(item.timestamp - targetMs);\n" +
"        if (diff < minDiff) {\n" +
"          minDiff = diff;\n" +
"          closest = item;\n" +
"        }\n" +
"      }\n" +
"      if (closest) {\n" +
"        if (closest.bitmap) return closest.bitmap;\n" +
"        if (closest.blob) {\n" +
"          try {\n" +
"            const bmp = await createImageBitmap(closest.blob);\n" +
"            return bmp;\n" +
"          } catch (e) {}\n" +
"        }\n" +
"      }\n" +
"      if (activeFrames.length > 0) return activeFrames[activeFrames.length - 1].bitmap;\n" +
"      return null;\n" +
"    }\n" +
"\n" +
"    // Cập nhật giao diện Timeline\n" +
"    function updateTimelineUi() {\n" +
"      const now = Date.now();\n" +
"      const elapsed = Math.max(1000, now - sessionStartMs);\n" +
"      bufCount.textContent = formatHms(elapsed);\n" +
"\n" +
"      let windowSpanMs = TOTAL_TIMELINE_MS;\n" +
"      if (zoomMode === '1h') windowSpanMs = 3600 * 1000;\n" +
"      else if (zoomMode === '10m') windowSpanMs = 600 * 1000;\n" +
"\n" +
"      // Thanh recorded bar:\n" +
"      let recordedPct = Math.min(100, (elapsed / windowSpanMs) * 100);\n" +
"      recordedBar.style.width = recordedPct + '%';\n" +
"\n" +
"      // Vị trí playhead:\n" +
"      let curTimeMs = isLive ? now : playbackTimestamp;\n" +
"      let relCur = curTimeMs - sessionStartMs;\n" +
"      let playheadPct = Math.max(0, Math.min(100, (relCur / windowSpanMs) * 100));\n" +
"      playhead.style.left = playheadPct + '%';\n" +
"\n" +
"      timeCurrent.textContent = formatHms(relCur);\n" +
"      timeDuration.textContent = formatHms(windowSpanMs);\n" +
"\n" +
"      // Trạng thái Live / Replay\n" +
"      if (isLive) {\n" +
"        btnLive.className = 'btn-live';\n" +
"        btnLiveText.textContent = '● ĐANG LIVE (0ms)';\n" +
"        liveDot.className = 'live-dot';\n" +
"        liveText.textContent = 'TRỰC TIẾP';\n" +
"        timeStatus.textContent = 'ĐANG PHÁT LIVE';\n" +
"        timeStatus.style.color = '#00F0FF';\n" +
"      } else {\n" +
"        const behindSec = Math.max(0, (now - curTimeMs) / 1000).toFixed(1);\n" +
"        btnLive.className = 'btn-live is-behind';\n" +
"        btnLiveText.textContent = '⚡ VỀ LIVE (-' + behindSec + 's)';\n" +
"        liveDot.className = 'live-dot paused';\n" +
"        liveText.textContent = 'TUA LẠI (-' + behindSec + 's)';\n" +
"        timeStatus.textContent = isPlaying ? 'ĐANG TUA LẠI (-' + behindSec + 's)' : 'TẠM DỪNG';\n" +
"        timeStatus.style.color = '#F59E0B';\n" +
"      }\n" +
"\n" +
"      // Cập nhật vùng chọn Trim\n" +
"      if (trimStartTimeMs !== null && trimEndTimeMs !== null && trimEndTimeMs > trimStartTimeMs) {\n" +
"        trimRegion.style.display = 'block';\n" +
"        const inPct = Math.max(0, Math.min(100, ((trimStartTimeMs - sessionStartMs) / windowSpanMs) * 100));\n" +
"        const outPct = Math.max(0, Math.min(100, ((trimEndTimeMs - sessionStartMs) / windowSpanMs) * 100));\n" +
"        trimRegion.style.left = inPct + '%';\n" +
"        trimRegion.style.width = Math.max(0.5, outPct - inPct) + '%';\n" +
"      } else if (trimStartTimeMs !== null) {\n" +
"        trimRegion.style.display = 'block';\n" +
"        const inPct = Math.max(0, Math.min(100, ((trimStartTimeMs - sessionStartMs) / windowSpanMs) * 100));\n" +
"        trimRegion.style.left = inPct + '%';\n" +
"        trimRegion.style.width = '3px';\n" +
"      } else {\n" +
"        trimRegion.style.display = 'none';\n" +
"      }\n" +
"    }\n" +
"\n" +
"    // Về Live ngay lập tức (Zero Latency)\n" +
"    function goLive() {\n" +
"      isLive = true;\n" +
"      isPlaying = true;\n" +
"      btnPlayPause.textContent = '⏸ Dừng';\n" +
"      if (activeFrames.length > 0) {\n" +
"        renderBitmap(activeFrames[activeFrames.length - 1].bitmap);\n" +
"      }\n" +
"      updateTimelineUi();\n" +
"      showToast('Đã quay về TRỰC TIẾP (Zero Latency)');\n" +
"    }\n" +
"\n" +
"    // Vòng lặp phát lại Replay\n" +
"    let lastReplayTick = performance.now();\n" +
"    async function replayLoop(now) {\n" +
"      if (!isLive && isPlaying) {\n" +
"        const delta = now - lastReplayTick;\n" +
"        const stepMs = delta * playbackSpeed;\n" +
"        playbackTimestamp += stepMs;\n" +
"        if (playbackTimestamp >= Date.now()) {\n" +
"          goLive();\n" +
"        } else {\n" +
"          const bmp = await getFrameAtTimestamp(playbackTimestamp);\n" +
"          if (bmp) renderBitmap(bmp);\n" +
"          updateTimelineUi();\n" +
"        }\n" +
"        lastReplayTick = now;\n" +
"      } else {\n" +
"        lastReplayTick = now;\n" +
"      }\n" +
"      requestAnimationFrame(replayLoop);\n" +
"    }\n" +
"    requestAnimationFrame(replayLoop);\n" +
"\n" +
"    // BỘ THU STREAM REALTIME + TỰ ĐỘNG KẾT NỐI LẠI (KHÔNG CẦN BẤM F5)\n" +
"    let isReaderActive = false;\n" +
"    let streamAbortController = null;\n" +
"\n" +
"    async function connectStream() {\n" +
"      while (true) {\n" +
"        try {\n" +
"          streamAbortController = new AbortController();\n" +
"          const resp = await fetch('/video', {\n" +
"            cache: 'no-store',\n" +
"            signal: streamAbortController.signal\n" +
"          });\n" +
"\n" +
"          if (resp.status !== 200 || !resp.body) {\n" +
"            standbyBox.style.display = 'flex';\n" +
"            await new Promise(r => setTimeout(r, 1000));\n" +
"            continue;\n" +
"          }\n" +
"\n" +
"          // Đã có luồng dữ liệu 200 OK -> ẩn ngay bảng chờ\n" +
"          standbyBox.style.display = 'none';\n" +
"          const reader = resp.body.getReader();\n" +
"          let buf = new Uint8Array(0);\n" +
"          lastFrameReceivedTime = Date.now();\n" +
"\n" +
"          while (true) {\n" +
"            const { done, value } = await reader.read();\n" +
"            if (done) break;\n" +
"            lastFrameReceivedTime = Date.now();\n" +
"\n" +
"            const newBuf = new Uint8Array(buf.length + value.length);\n" +
"            newBuf.set(buf);\n" +
"            newBuf.set(value, buf.length);\n" +
"            buf = newBuf;\n" +
"\n" +
"            // Tách frame JPEG\n" +
"            while (true) {\n" +
"              let soi = -1;\n" +
"              for (let i = 0; i < buf.length - 1; i++) {\n" +
"                if (buf[i] === 0xFF && buf[i+1] === 0xD8) { soi = i; break; }\n" +
"              }\n" +
"              if (soi === -1) break;\n" +
"\n" +
"              let eoi = -1;\n" +
"              for (let i = soi + 2; i < buf.length - 1; i++) {\n" +
"                if (buf[i] === 0xFF && buf[i+1] === 0xD9) { eoi = i + 2; break; }\n" +
"              }\n" +
"              if (eoi === -1) break;\n" +
"\n" +
"              const jpegBytes = buf.slice(soi, eoi);\n" +
"              buf = buf.slice(eoi);\n" +
"\n" +
"              const blob = new Blob([jpegBytes], { type: 'image/jpeg' });\n" +
"              try {\n" +
"                const bmp = await createImageBitmap(blob);\n" +
"                const nowMs = Date.now();\n" +
"\n" +
"                // 1. Thêm vào activeFrames\n" +
"                activeFrames.push({ timestamp: nowMs, bitmap: bmp, blob: blob });\n" +
"                if (activeFrames.length > MAX_ACTIVE_FRAMES) {\n" +
"                  const old = activeFrames.shift();\n" +
"                  if (old && old.bitmap) old.bitmap.close();\n" +
"                }\n" +
"\n" +
"                // 2. Thêm vào 24H archive (1 frame/giây để tiết kiệm RAM tối đa)\n" +
"                const curSec = Math.floor(nowMs / 1000);\n" +
"                if (curSec !== lastArchiveSec) {\n" +
"                  lastArchiveSec = curSec;\n" +
"                  archiveFrames.push({ timestamp: nowMs, blob: blob });\n" +
"                  if (archiveFrames.length > 86400) archiveFrames.shift();\n" +
"                }\n" +
"\n" +
"                if (isLive) {\n" +
"                  renderBitmap(bmp);\n" +
"                }\n" +
"                updateTimelineUi();\n" +
"\n" +
"                fpsCounter++;\n" +
"                const tNow = performance.now();\n" +
"                if (tNow - lastFpsCalc >= 1000) {\n" +
"                  fpsVal.textContent = fpsCounter;\n" +
"                  fpsCounter = 0;\n" +
"                  lastFpsCalc = tNow;\n" +
"                }\n" +
"              } catch (e) {}\n" +
"            }\n" +
"          }\n" +
"        } catch (err) {\n" +
"          standbyBox.style.display = 'flex';\n" +
"          await new Promise(r => setTimeout(r, 1000));\n" +
"        }\n" +
"      }\n" +
"    }\n" +
"    connectStream();\n" +
"\n" +
"    // Watchdog giám sát mất tín hiệu: Tự động kết nối lại khi robot bật camera\n" +
"    setInterval(() => {\n" +
"      const now = Date.now();\n" +
"      if (lastFrameReceivedTime > 0 && (now - lastFrameReceivedTime > 3000)) {\n" +
"        standbyBox.style.display = 'flex';\n" +
"        fpsVal.textContent = '0';\n" +
"        if (streamAbortController) {\n" +
"          try { streamAbortController.abort(); } catch (e) {}\n" +
"        }\n" +
"      }\n" +
"    }, 1500);\n" +
"\n" +
"    // Xử lý Timeline Click / Drag (Scrubbing)\n" +
"    function seekFromEvent(e) {\n" +
"      const rect = timelineTrack.getBoundingClientRect();\n" +
"      const pos = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));\n" +
"      let windowSpanMs = TOTAL_TIMELINE_MS;\n" +
"      if (zoomMode === '1h') windowSpanMs = 3600 * 1000;\n" +
"      else if (zoomMode === '10m') windowSpanMs = 600 * 1000;\n" +
"\n" +
"      const targetMs = sessionStartMs + (pos * windowSpanMs);\n" +
"      const now = Date.now();\n" +
"\n" +
"      if (targetMs >= now - 400) {\n" +
"        goLive();\n" +
"      } else {\n" +
"        isLive = false;\n" +
"        playbackTimestamp = targetMs;\n" +
"        getFrameAtTimestamp(targetMs).then(bmp => {\n" +
"          if (bmp) renderBitmap(bmp);\n" +
"        });\n" +
"        updateTimelineUi();\n" +
"      }\n" +
"    }\n" +
"\n" +
"    let isDragging = false;\n" +
"    timelineTrack.addEventListener('mousedown', e => {\n" +
"      isDragging = true;\n" +
"      seekFromEvent(e);\n" +
"    });\n" +
"    window.addEventListener('mousemove', e => { if (isDragging) seekFromEvent(e); });\n" +
"    window.addEventListener('mouseup', () => { isDragging = false; });\n" +
"\n" +
"    // Zoom buttons\n" +
"    function setZoom(mode) {\n" +
"      zoomMode = mode;\n" +
"      document.getElementById('zoom24h').className = 'btn-zoom' + (mode === '24h' ? ' active' : '');\n" +
"      document.getElementById('zoom1h').className = 'btn-zoom' + (mode === '1h' ? ' active' : '');\n" +
"      document.getElementById('zoom10m').className = 'btn-zoom' + (mode === '10m' ? ' active' : '');\n" +
"      const ruler = document.getElementById('timelineRuler');\n" +
"      if (mode === '24h') {\n" +
"        ruler.innerHTML = '<span>00:00:00</span><span>04:00:00</span><span>08:00:00</span><span>12:00:00</span><span>16:00:00</span><span>20:00:00</span><span>24:00:00</span>';\n" +
"      } else if (mode === '1h') {\n" +
"        ruler.innerHTML = '<span>00:00</span><span>10:00</span><span>20:00</span><span>30:00</span><span>40:00</span><span>50:00</span><span>60:00</span>';\n" +
"      } else {\n" +
"        ruler.innerHTML = '<span>00:00</span><span>02:00</span><span>04:00</span><span>06:00</span><span>08:00</span><span>10:00</span>';\n" +
"      }\n" +
"      updateTimelineUi();\n" +
"    }\n" +
"    document.getElementById('zoom24h').addEventListener('click', () => setZoom('24h'));\n" +
"    document.getElementById('zoom1h').addEventListener('click', () => setZoom('1h'));\n" +
"    document.getElementById('zoom10m').addEventListener('click', () => setZoom('10m'));\n" +
"\n" +
"    // Play / Pause\n" +
"    btnPlayPause.addEventListener('click', () => {\n" +
"      if (isLive) {\n" +
"        isLive = false;\n" +
"        isPlaying = false;\n" +
"        playbackTimestamp = Date.now();\n" +
"        btnPlayPause.textContent = '▶ Tiếp tục';\n" +
"      } else {\n" +
"        isPlaying = !isPlaying;\n" +
"        btnPlayPause.textContent = isPlaying ? '⏸ Dừng' : '▶ Tiếp tục';\n" +
"      }\n" +
"      updateTimelineUi();\n" +
"    });\n" +
"\n" +
"    btnLive.addEventListener('click', goLive);\n" +
"\n" +
"    document.getElementById('btnBack2s').addEventListener('click', () => {\n" +
"      isLive = false;\n" +
"      const cur = isLive ? Date.now() : playbackTimestamp;\n" +
"      playbackTimestamp = Math.max(sessionStartMs, cur - 2000);\n" +
"      getFrameAtTimestamp(playbackTimestamp).then(bmp => { if (bmp) renderBitmap(bmp); });\n" +
"      updateTimelineUi();\n" +
"    });\n" +
"    document.getElementById('btnFwd2s').addEventListener('click', () => {\n" +
"      if (isLive) return;\n" +
"      playbackTimestamp += 2000;\n" +
"      if (playbackTimestamp >= Date.now()) {\n" +
"        goLive();\n" +
"      } else {\n" +
"        getFrameAtTimestamp(playbackTimestamp).then(bmp => { if (bmp) renderBitmap(bmp); });\n" +
"        updateTimelineUi();\n" +
"      }\n" +
"    });\n" +
"\n" +
"    document.getElementById('selSpeed').addEventListener('change', e => {\n" +
"      playbackSpeed = parseFloat(e.target.value);\n" +
"    });\n" +
"\n" +
"    // ĐẶT ĐIỂM ĐẦU / ĐIỂM CUỐI (TRIM IN / OUT)\n" +
"    document.getElementById('btnSetIn').addEventListener('click', () => {\n" +
"      trimStartTimeMs = isLive ? Date.now() : playbackTimestamp;\n" +
"      if (trimEndTimeMs !== null && trimEndTimeMs <= trimStartTimeMs) trimEndTimeMs = null;\n" +
"      updateTimelineUi();\n" +
"      showToast('Đã đặt ĐIỂM ĐẦU: ' + formatHms(trimStartTimeMs - sessionStartMs));\n" +
"    });\n" +
"\n" +
"    document.getElementById('btnSetOut').addEventListener('click', () => {\n" +
"      const cur = isLive ? Date.now() : playbackTimestamp;\n" +
"      if (trimStartTimeMs === null) trimStartTimeMs = Math.max(sessionStartMs, cur - 15000);\n" +
"      if (cur <= trimStartTimeMs) {\n" +
"        showToast('Điểm kết thúc phải lớn hơn điểm bắt đầu!');\n" +
"        return;\n" +
"      }\n" +
"      trimEndTimeMs = cur;\n" +
"      updateTimelineUi();\n" +
"      showToast('Đã đặt ĐIỂM CUỐI: ' + formatHms(trimEndTimeMs - sessionStartMs));\n" +
"    });\n" +
"\n" +
"    // TẠO ĐOẠN CẮT TỪ [IN - OUT]\n" +
"    document.getElementById('btnCreateClip').addEventListener('click', () => {\n" +
"      if (trimStartTimeMs === null || trimEndTimeMs === null || trimEndTimeMs <= trimStartTimeMs) {\n" +
"        showToast('Vui lòng đặt cả [Điểm Đầu] và [Điểm Cuối] trước khi tạo đoạn cắt!');\n" +
"        return;\n" +
"      }\n" +
"      addClipToList(trimStartTimeMs, trimEndTimeMs);\n" +
"      trimStartTimeMs = null;\n" +
"      trimEndTimeMs = null;\n" +
"      updateTimelineUi();\n" +
"    });\n" +
"\n" +
"    // CẮT NHANH 30S VỪA QUA\n" +
"    document.getElementById('btnQuickClip30').addEventListener('click', () => {\n" +
"      const now = Date.now();\n" +
"      const start = Math.max(sessionStartMs, now - 30000);\n" +
"      addClipToList(start, now, 'Khoảnh khắc 30s');\n" +
"    });\n" +
"\n" +
"    // Thêm clip vào Danh Sách Đoạn Cắt\n" +
"    function addClipToList(startMs, endMs, customName) {\n" +
"      const durSec = Math.max(1, Math.round((endMs - startMs) / 1000));\n" +
"      const clipId = 'clip_' + Date.now();\n" +
"      const name = customName || ('Đoạn cắt #' + (savedClips.length + 1) + ' (' + durSec + 's)');\n" +
"      const thumbUrl = canvas.toDataURL('image/jpeg', 0.6);\n" +
"\n" +
"      const clip = {\n" +
"        id: clipId,\n" +
"        name: name,\n" +
"        startMs: startMs,\n" +
"        endMs: endMs,\n" +
"        durSec: durSec,\n" +
"        thumbUrl: thumbUrl\n" +
"      };\n" +
"      savedClips.unshift(clip);\n" +
"      renderClipsList();\n" +
"      showToast('Đã thêm \"' + name + '\" vào Danh Sách Đoạn Cắt!');\n" +
"    }\n" +
"\n" +
"    function renderClipsList() {\n" +
"      renderUnifiedAssets();\n" +
"    }\n" +
"\n" +
"    function escHtml(s) {\n" +
"      return String(s == null ? '' : s)\n" +
"        .replace(/&/g, '&amp;')\n" +
"        .replace(/</g, '&lt;')\n" +
"        .replace(/>/g, '&gt;')\n" +
"        .replace(/\"/g, '&quot;')\n" +
"        .replace(/'/g, '&#39;');\n" +
"    }\n" +
"\n" +
"    function renderUnifiedAssets() {\n" +
"      let objCount = 0, glbCount = 0, clipCount = savedClips.length;\n" +
"      savedModels.forEach(m => {\n" +
"        const fmt = (m.format || '').toUpperCase();\n" +
"        if (fmt === 'OBJ') objCount++;\n" +
"        else if (fmt === 'GLB') glbCount++;\n" +
"      });\n" +
"      if (countAll) countAll.textContent = (savedModels.length + clipCount);\n" +
"      if (countObj) countObj.textContent = objCount;\n" +
"      if (countGlb) countGlb.textContent = glbCount;\n" +
"      if (countClips) countClips.textContent = clipCount;\n" +
"      if (clipsCount) clipsCount.textContent = clipCount;\n" +
"\n" +
"      const items = [];\n" +
"      if (activeFilter === 'all' || activeFilter === 'obj') {\n" +
"        savedModels.filter(m => (m.format || '').toUpperCase() === 'OBJ').forEach(m => items.push({ type: 'obj', data: m }));\n" +
"      }\n" +
"      if (activeFilter === 'all' || activeFilter === 'glb') {\n" +
"        savedModels.filter(m => (m.format || '').toUpperCase() === 'GLB').forEach(m => items.push({ type: 'glb', data: m }));\n" +
"      }\n" +
"      if (activeFilter === 'all' || activeFilter === 'clip') {\n" +
"        savedClips.forEach(c => items.push({ type: 'clip', data: c }));\n" +
"      }\n" +
"\n" +
"      if (!unifiedAssetGrid) return;\n" +
"      if (items.length === 0) {\n" +
"        unifiedAssetGrid.innerHTML = '<div class=\"clip-empty\" style=\"grid-column: 1/-1;\">Chưa có tài nguyên nào trong mục này. Dùng các nút phía trên để tải lên mô hình 3D hoặc tạo đoạn cắt video!</div>';\n" +
"        return;\n" +
"      }\n" +
"\n" +
"      let html = '';\n" +
"      items.forEach(item => {\n" +
"        if (item.type === 'obj') {\n" +
"          const m = item.data;\n" +
"          const modelId = m.session_id || m.id || '';\n" +
"          const dims = m.dimensions_meters || {};\n" +
"          const dimStr = (dims.length_meters !== undefined ? dims.length_meters + 'm × ' : '') +\n" +
"                         (dims.width_meters !== undefined ? dims.width_meters + 'm × ' : '') +\n" +
"                         (dims.height_meters !== undefined ? dims.height_meters + 'm' : '—');\n" +
"          const furnCount = m.furniture_count || (m.furniture_items ? m.furniture_items.length : 0);\n" +
"          const sizeKb = Math.round((m.file_size_bytes || 0) / 1024);\n" +
"          const rawName = m.model_name || m.source_filename || 'Mô hình 3D (.OBJ)';\n" +
"          const safeName = escHtml(rawName);\n" +
"          const safeId = escHtml(modelId);\n" +
"          const assetsList = Array.isArray(m.assets) ? m.assets : [];\n" +
"          const texAssets = assetsList.filter(a => (a.asset_type || '').toUpperCase() === 'TEXTURE');\n" +
"          const mtlAssets = assetsList.filter(a => (a.asset_type || '').toUpperCase() === 'MTL');\n" +
"          const thumbHtml = m.preview_url\n" +
"            ? '<img src=\"' + escHtml(m.preview_url) + '\" class=\"asset-thumb-img\" alt=\"Texture\">'\n" +
"            : '🧊';\n" +
"          let assetLinksHtml = '';\n" +
"          if (texAssets.length > 0) {\n" +
"            assetLinksHtml += '<a href=\"' + escHtml(texAssets[0].url || ('/api/models/asset?id=' + encodeURIComponent(modelId) + '&file=' + encodeURIComponent(texAssets[0].file_name))) + '\" target=\"_blank\" class=\"btn-asset-act\" title=\"Xem ảnh texture đã lưu trong DB\">🖼️ Ảnh (' + texAssets.length + ')</a>';\n" +
"          }\n" +
"          if (mtlAssets.length > 0) {\n" +
"            assetLinksHtml += '<a href=\"/api/models/download?id=' + encodeURIComponent(modelId) + '&file=' + encodeURIComponent(mtlAssets[0].file_name) + '\" download class=\"btn-asset-act\" title=\"Tải tệp vật liệu .MTL\">🎨 .MTL</a>';\n" +
"          }\n" +
"          html += '<div class=\"asset-card pc-only-3d\">' +\n" +
"            '<div class=\"asset-card-top\">' +\n" +
"              '<div class=\"asset-thumb-box\" style=\"color:#00F0FF;\">' + thumbHtml + '</div>' +\n" +
"              '<div class=\"asset-card-info\">' +\n" +
"                '<div class=\"asset-card-title\" title=\"' + safeName + '\">' + safeName + '</div>' +\n" +
"                '<span class=\"asset-badge obj\">MÔ HÌNH OBJ</span>' +\n" +
"              '</div>' +\n" +
"            '</div>' +\n" +
"            '<div class=\"asset-card-specs\">' +\n" +
"              '<div>• Kích thước: <strong>' + dimStr + '</strong></div>' +\n" +
"              '<div>• Nội thất ID: <strong>' + furnCount + ' đối tượng</strong> • File: ' + sizeKb + ' KB</div>' +\n" +
"              '<div>• Texture ảnh: <strong>' + texAssets.length + '</strong> • MTL: <strong>' + mtlAssets.length + '</strong> (SQLite Global)</div>' +\n" +
"            '</div>' +\n" +
"            '<div class=\"asset-card-actions\">' +\n" +
"              '<a href=\"/api/models/download?id=' + encodeURIComponent(modelId) + '&type=main\" download class=\"btn-asset-act\" title=\"Tải file .OBJ về máy\">📥 Tải .OBJ</a>' +\n" +
"              assetLinksHtml +\n" +
"              '<a href=\"/api/models/download?id=' + encodeURIComponent(modelId) + '&type=meta\" download class=\"btn-asset-act\" title=\"Tải metadata.json\">📄 Metadata</a>' +\n" +
"              '<button type=\"button\" class=\"btn-asset-act danger\" onclick=\"deleteModelAsset(\\'' + safeId + '\\')\" title=\"Xóa mô hình\">🗑️ Xóa</button>' +\n" +
"            '</div>' +\n" +
"          '</div>';\n" +
"        } else if (item.type === 'glb') {\n" +
"          const m = item.data;\n" +
"          const modelId = m.session_id || m.id || '';\n" +
"          const dims = m.dimensions_meters || {};\n" +
"          const dimStr = (dims.length_meters !== undefined ? dims.length_meters + 'm × ' : '') +\n" +
"                         (dims.width_meters !== undefined ? dims.width_meters + 'm × ' : '') +\n" +
"                         (dims.height_meters !== undefined ? dims.height_meters + 'm' : '—');\n" +
"          const sizeKb = Math.round((m.file_size_bytes || 0) / 1024);\n" +
"          const rawName = m.model_name || m.source_filename || 'Phòng GLB 3D';\n" +
"          const safeName = escHtml(rawName);\n" +
"          const safeId = escHtml(modelId);\n" +
"          html += '<div class=\"asset-card pc-only-3d\">' +\n" +
"            '<div class=\"asset-card-top\">' +\n" +
"              '<div class=\"asset-thumb-box\" style=\"color:#8B5CF6;\">🌐</div>' +\n" +
"              '<div class=\"asset-card-info\">' +\n" +
"                '<div class=\"asset-card-title\" title=\"' + safeName + '\">' + safeName + '</div>' +\n" +
"                '<span class=\"asset-badge glb\">FILE GLB 3D</span>' +\n" +
"              '</div>' +\n" +
"            '</div>' +\n" +
"            '<div class=\"asset-card-specs\">' +\n" +
"              '<div>• Kích thước: <strong>' + dimStr + '</strong></div>' +\n" +
"              '<div>• glTF 2.0 Binary • Dung lượng: ' + sizeKb + ' KB (SQLite Global)</div>' +\n" +
"            '</div>' +\n" +
"            '<div class=\"asset-card-actions\">' +\n" +
"              '<a href=\"/api/models/download?id=' + encodeURIComponent(modelId) + '&type=main\" download class=\"btn-asset-act\" title=\"Tải file .GLB về máy\">📥 Tải .GLB</a>' +\n" +
"              '<a href=\"/api/models/download?id=' + encodeURIComponent(modelId) + '&type=meta\" download class=\"btn-asset-act\" title=\"Tải metadata.json\">📄 Metadata</a>' +\n" +
"              '<button type=\"button\" class=\"btn-asset-act danger\" onclick=\"deleteModelAsset(\\'' + safeId + '\\')\" title=\"Xóa file GLB\">🗑️ Xóa</button>' +\n" +
"            '</div>' +\n" +
"          '</div>';\n" +
"        } else if (item.type === 'clip') {\n" +
"          const clip = item.data;\n" +
"          const thumbHtml = clip.thumbUrl\n" +
"            ? '<img src=\"' + clip.thumbUrl + '\" class=\"asset-thumb-img\" alt=\"Thumb\">'\n" +
"            : '🎬';\n" +
"          const timeStr = '⏱ ' + formatHms(clip.startMs - sessionStartMs) + ' ➜ ' + formatHms(clip.endMs - sessionStartMs);\n" +
"          html += '<div class=\"asset-card\" id=\"card_' + escHtml(clip.id) + '\">' +\n" +
"            '<div class=\"asset-card-top\">' +\n" +
"              '<div class=\"asset-thumb-box\">' + thumbHtml + '</div>' +\n" +
"              '<div class=\"asset-card-info\">' +\n" +
"                '<div class=\"asset-card-title\" title=\"' + escHtml(clip.name) + '\">' + escHtml(clip.name) + '</div>' +\n" +
"                '<span class=\"asset-badge clip\">ĐOẠN CẮT VIDEO</span>' +\n" +
"              '</div>' +\n" +
"            '</div>' +\n" +
"            '<div class=\"asset-card-specs\">' +\n" +
"              '<div>' + timeStr + ' (' + clip.durSec + 's)</div>' +\n" +
"            '</div>' +\n" +
"            '<div class=\"asset-card-actions\">' +\n" +
"              '<button type=\"button\" class=\"btn-asset-act\" onclick=\"playClip(\\'' + escHtml(clip.id) + '\\')\" title=\"Xem lại\">▶ Xem lại</button>' +\n" +
"              '<button type=\"button\" class=\"btn-asset-act\" onclick=\"downloadExactClip(\\'' + escHtml(clip.id) + '\\')\" title=\"Tải video\">📥 Tải Video</button>' +\n" +
"              '<button type=\"button\" class=\"btn-asset-act danger\" onclick=\"deleteClip(\\'' + escHtml(clip.id) + '\\')\" title=\"Xóa clip\">🗑️ Xóa</button>' +\n" +
"            '</div>' +\n" +
"          '</div>';\n" +
"        }\n" +
"      });\n" +
"      unifiedAssetGrid.innerHTML = html;\n" +
"    }\n" +
"\n" +
"    window.deleteClip = function(id) {\n" +
"      const idx = savedClips.findIndex(c => c.id === id);\n" +
"      if (idx !== -1) {\n" +
"        savedClips.splice(idx, 1);\n" +
"        renderUnifiedAssets();\n" +
"        showToast('Đã xóa clip');\n" +
"      }\n" +
"    };\n" +
"\n" +
"    window.deleteModelAsset = function(id) {\n" +
"      if (!confirm('Bạn có chắc chắn muốn xóa tài nguyên 3D này khỏi bộ nhớ?')) return;\n" +
"      fetch('/api/models/delete?id=' + encodeURIComponent(id))\n" +
"        .then(r => r.json())\n" +
"        .then(res => {\n" +
"          if (res && res.status === 'success') {\n" +
"            showToast('✔ Đã xóa mô hình thành công!');\n" +
"            fetchSavedModels();\n" +
"          } else {\n" +
"            showToast('❌ Lỗi khi xóa mô hình');\n" +
"          }\n" +
"        })\n" +
"        .catch(() => showToast('❌ Lỗi kết nối khi xóa mô hình'));\n" +
"    };\n" +
"\n" +
"    function fetchSavedModels() {\n" +
"      fetch('/api/models/list')\n" +
"        .then(r => r.json())\n" +
"        .then(data => {\n" +
"          if (data && data.status === 'success' && Array.isArray(data.models)) {\n" +
"            savedModels = data.models;\n" +
"          } else {\n" +
"            savedModels = [];\n" +
"          }\n" +
"          renderUnifiedAssets();\n" +
"        })\n" +
"        .catch(err => {\n" +
"          console.warn('Lỗi tải danh sách mô hình 3D:', err);\n" +
"          renderUnifiedAssets();\n" +
"        });\n" +
"    }\n" +
"\n" +
"    function setTab(tab, filter) {\n" +
"      [tabAll, tabObj, tabGlb, tabClips].forEach(t => t && t.classList.remove('active'));\n" +
"      if (tab) tab.classList.add('active');\n" +
"      activeFilter = filter;\n" +
"      renderUnifiedAssets();\n" +
"    }\n" +
"    if (tabAll) tabAll.onclick = () => setTab(tabAll, 'all');\n" +
"    if (tabObj) tabObj.onclick = () => setTab(tabObj, 'obj');\n" +
"    if (tabGlb) tabGlb.onclick = () => setTab(tabGlb, 'glb');\n" +
"    if (tabClips) tabClips.onclick = () => setTab(tabClips, 'clip');\n" +
"\n" +
// Xem lại đoạn clip\n" +
"    window.playClip = function(id) {\n" +
"      const clip = savedClips.find(c => c.id === id);\n" +
"      if (!clip) return;\n" +
"      isLive = false;\n" +
"      isPlaying = true;\n" +
"      btnPlayPause.textContent = '⏸ Dừng';\n" +
"      playbackTimestamp = clip.startMs;\n" +
"      trimStartTimeMs = clip.startMs;\n" +
"      trimEndTimeMs = clip.endMs;\n" +
"      updateTimelineUi();\n" +
"      showToast('Đang phát lại đoạn: ' + clip.name);\n" +
"    };\n" +
"\n" +
"    // FIX TRIỆT ĐỂ: TẢI CHÍNH XÁC TỪ ĐIỂM ĐẦU ĐẾN ĐIỂM CUỐI (KHÔNG BỊ TẢI TỚI LIVE)\n" +
"    window.downloadExactClip = async function(id) {\n" +
"      const clip = savedClips.find(c => c.id === id);\n" +
"      if (!clip) return;\n" +
"\n" +
"      // Thu thập frame ĐÚNG VÀ ĐỦ trong phạm vi [startMs, endMs]:\n" +
"      const framesToExport = [];\n" +
"\n" +
"      // 1. Thêm từ archiveFrames\n" +
"      for (const item of archiveFrames) {\n" +
"        if (item.timestamp >= clip.startMs && item.timestamp <= clip.endMs) {\n" +
"          framesToExport.push(item);\n" +
"        }\n" +
"      }\n" +
"      // 2. Thêm từ activeFrames nếu trong khoảng thời gian\n" +
"      for (const item of activeFrames) {\n" +
"        if (item.timestamp >= clip.startMs && item.timestamp <= clip.endMs) {\n" +
"          if (!framesToExport.some(f => Math.abs(f.timestamp - item.timestamp) < 50)) {\n" +
"            framesToExport.push(item);\n" +
"          }\n" +
"        }\n" +
"      }\n" +
"      framesToExport.sort((a, b) => a.timestamp - b.timestamp);\n" +
"\n" +
"      if (framesToExport.length === 0) {\n" +
"        showToast('Không tìm thấy frame nào trong khoảng thời gian của clip này');\n" +
"        return;\n" +
"      }\n" +
"\n" +
"      showToast('Đang đóng gói clip ' + clip.name + ' (' + framesToExport.length + ' frames)...');\n" +
"      exportProgress.style.display = 'block';\n" +
"      exportFill.style.width = '0%';\n" +
"\n" +
"      const offCanvas = document.createElement('canvas');\n" +
"      offCanvas.width = canvas.width;\n" +
"      offCanvas.height = canvas.height;\n" +
"      const offCtx = offCanvas.getContext('2d');\n" +
"\n" +
"      const stream = offCanvas.captureStream(25);\n" +
"      const mediaRecorder = new MediaRecorder(stream, { mimeType: 'video/webm' });\n" +
"      const chunks = [];\n" +
"      mediaRecorder.ondataavailable = e => { if (e.data.size > 0) chunks.push(e.data); };\n" +
"\n" +
"      const exportStartTime = performance.now();\n" +
"      mediaRecorder.onstop = async () => {\n" +
"        const exportEndTime = performance.now();\n" +
"        const recordedMs = Math.round(exportEndTime - exportStartTime);\n" +
"        const rawBlob = new Blob(chunks, { type: 'video/webm' });\n" +
"        let finalBlob = rawBlob;\n" +
"        if (typeof ysFixWebmDuration === 'function') {\n" +
"          try {\n" +
"            finalBlob = await ysFixWebmDuration(rawBlob, recordedMs);\n" +
"          } catch (e) {\n" +
"            console.warn('Lỗi fix duration:', e);\n" +
"          }\n" +
"        }\n" +
"        const url = URL.createObjectURL(finalBlob);\n" +
"        const a = document.createElement('a');\n" +
"        a.href = url;\n" +
"        a.download = clip.name.replace(/[^a-zA-Z0-9_-]/g, '_') + '.webm';\n" +
"        a.click();\n" +
"        URL.revokeObjectURL(url);\n" +
"        exportProgress.style.display = 'none';\n" +
"        showToast('Đã tải thành công ' + clip.name + ' (Đã mở khóa tua video, mất icon LIVE)!');\n" +
"      };\n" +
"\n" +
"      mediaRecorder.start();\n" +
"      let count = 0;\n" +
"      for (const item of framesToExport) {\n" +
"        let bmp = item.bitmap;\n" +
"        let needClose = false;\n" +
"        if (!bmp && item.blob) {\n" +
"          try { bmp = await createImageBitmap(item.blob); needClose = true; } catch (e) {}\n" +
"        }\n" +
"        if (bmp) {\n" +
"          offCtx.drawImage(bmp, 0, 0);\n" +
"          if (needClose) bmp.close();\n" +
"        }\n" +
"        count++;\n" +
"        exportFill.style.width = Math.round((count / framesToExport.length) * 100) + '%';\n" +
"        await new Promise(r => setTimeout(r, 35));\n" +
"      }\n" +
"      mediaRecorder.stop();\n" +
"    };\n" +
"\n" +
"    // Chụp ảnh frame đang xem\n" +
"    document.getElementById('btnSnapshot').addEventListener('click', () => {\n" +
"      const shutter = document.getElementById('flashShutter');\n" +
"      shutter.style.opacity = '0.85';\n" +
"      setTimeout(() => { shutter.style.opacity = '0'; }, 100);\n" +
"\n" +
"      canvas.toBlob(blob => {\n" +
"        if (!blob) return;\n" +
"        const url = URL.createObjectURL(blob);\n" +
"        const a = document.createElement('a');\n" +
"        a.href = url;\n" +
"        a.download = 'robot_snapshot_' + Date.now() + '.jpg';\n" +
"        a.click();\n" +
"        URL.revokeObjectURL(url);\n" +
"        showToast('Đã lưu ảnh chụp về máy!');\n" +
"      }, 'image/jpeg', 0.95);\n" +
"    });\n" +
"\n" +
"    // Tải MP4 gốc từ Camera máy xe\n" +
"    document.getElementById('btnDownloadFull').addEventListener('click', () => {\n" +
"      window.open('/download', '_blank');\n" +
"    });\n" +
"\n" +
"    // Toàn màn hình\n" +
"    document.getElementById('btnFullscreen').addEventListener('click', () => {\n" +
"      const card = document.getElementById('viewportCard');\n" +
"      if (!document.fullscreenElement) {\n" +
"        card.requestFullscreen().catch(() => {});\n" +
"      } else {\n" +
"        document.exitFullscreen().catch(() => {});\n" +
"      }\n" +
"    });\n" +
"\n" +
"    // ==========================================\n" +
"    // XỬ LÝ NHẬP MÔ HÌNH 3D (OBJ & GLB)\n" +
"    // ==========================================\n" +
"    const btnImportObj = document.getElementById('btnImportObj');\n" +
"    const btnImportGlb = document.getElementById('btnImportGlb');\n" +
"    const inputObjFiles = document.getElementById('inputObjFiles');\n" +
"    const inputGlbFile = document.getElementById('inputGlbFile');\n" +
"    const modelProgress = document.getElementById('modelProgress');\n" +
"    const modelFill = document.getElementById('modelFill');\n" +
"\n" +
"    const unitModal = document.getElementById('unitModal');\n" +
"    const objModelNameInput = document.getElementById('objModelNameInput');\n" +
"    const objUnitSelect = document.getElementById('objUnitSelect');\n" +
"    const btnCancelObjModal = document.getElementById('btnCancelObjModal');\n" +
"    const btnConfirmObjUpload = document.getElementById('btnConfirmObjUpload');\n" +
"\n" +
"    let pendingObjFiles = null;\n" +
"\n" +
"    const btnBarImportObj = document.getElementById('btnBarImportObj');\n" +
"    const btnBarImportGlb = document.getElementById('btnBarImportGlb');\n" +
"    if (btnBarImportObj) btnBarImportObj.addEventListener('click', () => btnImportObj.click());\n" +
"    if (btnBarImportGlb) btnBarImportGlb.addEventListener('click', () => btnImportGlb.click());\n" +
"\n" +
"    // 1. Nhập mô hình 3D (OBJ + textures, chặn GLB)\n" +
"    btnImportObj.addEventListener('click', () => {\n" +
"      inputObjFiles.value = '';\n" +
"      inputObjFiles.click();\n" +
"    });\n" +
"\n" +
"    inputObjFiles.addEventListener('change', () => {\n" +
"      const files = Array.from(inputObjFiles.files || []);\n" +
"      if (!files || files.length === 0) return;\n" +
"\n" +
"      // KIỂM TRA CHẶN GLB Ở NÚT NÀY\n" +
"      for (const f of files) {\n" +
"        if (f.name.toLowerCase().endsWith('.glb')) {\n" +
"          showToast('❌ Nút \"Nhập mô hình 3D\" KHÔNG nhận file .glb! Vui lòng dùng nút \"Nhập file GLB\".');\n" +
"          inputObjFiles.value = '';\n" +
"          return;\n" +
"        }\n" +
"      }\n" +
"\n" +
"      // Kiểm tra có ít nhất 1 file .obj\n" +
"      const hasObj = files.some(f => f.name.toLowerCase().endsWith('.obj'));\n" +
"      if (!hasObj) {\n" +
"        showToast('❌ Vui lòng chọn ít nhất một tệp .obj!');\n" +
"        inputObjFiles.value = '';\n" +
"        return;\n" +
"      }\n" +
"\n" +
"      const mainObj = files.find(f => f.name.toLowerCase().endsWith('.obj'));\n" +
"      objModelNameInput.value = mainObj ? mainObj.name.replace(/\\.obj$/i, '') : 'Phòng 3D';\n" +
"      pendingObjFiles = files;\n" +
"      unitModal.style.display = 'flex';\n" +
"    });\n" +
"\n" +
"    btnCancelObjModal.addEventListener('click', () => {\n" +
"      unitModal.style.display = 'none';\n" +
"      pendingObjFiles = null;\n" +
"      inputObjFiles.value = '';\n" +
"    });\n" +
"\n" +
"    btnConfirmObjUpload.addEventListener('click', () => {\n" +
"      if (!pendingObjFiles || pendingObjFiles.length === 0) {\n" +
"        unitModal.style.display = 'none';\n" +
"        return;\n" +
"      }\n" +
"      const modelName = objModelNameInput.value.trim() || 'Phòng 3D';\n" +
"      const unit = objUnitSelect.value;\n" +
"      const filesToUpload = pendingObjFiles;\n" +
"      unitModal.style.display = 'none';\n" +
"      pendingObjFiles = null;\n" +
"\n" +
"      uploadObjPipeline(filesToUpload, modelName, unit);\n" +
"    });\n" +
"\n" +
"    function uploadObjPipeline(files, modelName, unit) {\n" +
"      const formData = new FormData();\n" +
"      formData.append('model_name', modelName);\n" +
"      formData.append('unit', unit);\n" +
"\n" +
"      let assetIdx = 0;\n" +
"      for (const f of files) {\n" +
"        if (f.name.toLowerCase().endsWith('.obj')) {\n" +
"          formData.append('obj_file', f, f.name);\n" +
"        } else {\n" +
"          formData.append('asset_' + (assetIdx++), f, f.name);\n" +
"        }\n" +
"      }\n" +
"\n" +
"      executeModelUpload('/api/models/upload-obj', formData, 'Mô hình 3D (OBJ)');\n" +
"    }\n" +
"\n" +
"    // 2. Nhập file GLB (Chỉ nhận GLB)\n" +
"    btnImportGlb.addEventListener('click', () => {\n" +
"      inputGlbFile.value = '';\n" +
"      inputGlbFile.click();\n" +
"    });\n" +
"\n" +
"    inputGlbFile.addEventListener('change', () => {\n" +
"      const file = (inputGlbFile.files && inputGlbFile.files.length > 0) ? inputGlbFile.files[0] : null;\n" +
"      if (!file) return;\n" +
"\n" +
"      if (!file.name.toLowerCase().endsWith('.glb')) {\n" +
"        showToast('❌ Nút \"Nhập file GLB\" CHỈ chấp nhận tệp có đuôi .glb!');\n" +
"        inputGlbFile.value = '';\n" +
"        return;\n" +
"      }\n" +
"\n" +
"      const formData = new FormData();\n" +
"      formData.append('model_name', file.name.replace(/\\.glb$/i, ''));\n" +
"      formData.append('glb_file', file, file.name);\n" +
"\n" +
"      executeModelUpload('/api/models/upload-glb', formData, 'Mô hình GLB');\n" +
"    });\n" +
"\n" +
"    function executeModelUpload(url, formData, label) {\n" +
"      modelProgress.style.display = 'block';\n" +
"      modelFill.style.width = '0%';\n" +
"      showToast('Đang tải lên ' + label + '...');\n" +
"\n" +
"      const xhr = new XMLHttpRequest();\n" +
"      xhr.open('POST', url, true);\n" +
"\n" +
"      xhr.upload.onprogress = e => {\n" +
"        if (e.lengthComputable) {\n" +
"          const pct = Math.round((e.loaded / e.total) * 100);\n" +
"          modelFill.style.width = pct + '%';\n" +
"        }\n" +
"      };\n" +
"\n" +
"      xhr.onload = () => {\n" +
"        modelProgress.style.display = 'none';\n" +
"        try {\n" +
"          const resp = JSON.parse(xhr.responseText);\n" +
"          if (xhr.status >= 200 && xhr.status < 300 && resp.status === 'success') {\n" +
"            showToast('✔ ' + resp.message);\n" +
"            fetchSavedModels();\n" +
"          } else {\n" +
"            const err = resp.message || 'Lỗi xử lý máy chủ (Mã: ' + xhr.status + ')';\n" +
"            showToast('❌ ' + err);\n" +
"          }\n" +
"        } catch (ex) {\n" +
"          showToast('❌ Lỗi định dạng phản hồi máy chủ');\n" +
"        }\n" +
"      };\n" +
"\n" +
"      xhr.onerror = () => {\n" +
"        modelProgress.style.display = 'none';\n" +
"        showToast('❌ Lỗi kết nối mạng khi tải lên mô hình');\n" +
"      };\n" +
"\n" +
"      xhr.send(formData);\n" +
"    }\n" +
"\n" +
"    // Tải danh sách mô hình đã lưu ngay khi mở trang và đồng bộ Global định kỳ\n" +
"    const btnRefreshDb = document.getElementById('btnRefreshDb');\n" +
"    if (btnRefreshDb) {\n" +
"      btnRefreshDb.addEventListener('click', () => {\n" +
"        fetchSavedModels();\n" +
"        showToast('Đang đồng bộ danh sách mô hình từ Database Global...');\n" +
"      });\n" +
"    }\n" +
"    fetchSavedModels();\n" +
"    setInterval(() => {\n" +
"      if (!document.hidden) fetchSavedModels();\n" +
"    }, 15000);\n" +
"    document.addEventListener('visibilitychange', () => {\n" +
"      if (!document.hidden) fetchSavedModels();\n" +
"    });\n" +
"\n" +
// Phím tắt bàn phím: Space (Play/Pause), L (Live), Mũi tên (Tua)\n" +
"    window.addEventListener('keydown', e => {\n" +
"      if (e.code === 'Space') {\n" +
"        e.preventDefault();\n" +
"        btnPlayPause.click();\n" +
"      } else if (e.code === 'KeyL') {\n" +
"        goLive();\n" +
"      } else if (e.code === 'ArrowLeft') {\n" +
"        document.getElementById('btnBack2s').click();\n" +
"      } else if (e.code === 'ArrowRight') {\n" +
"        document.getElementById('btnFwd2s').click();\n" +
"      }\n" +
"    });\n" +
"  </script>\n" +
"</body>\n" +
"</html>");
    }
}
