# CleanTuBer

**CleanTuBer** là ứng dụng xem video trên điện thoại Android, tập trung vào trải nghiệm gọn nhẹ, mượt mà và hạn chế xao nhãng.

> **Phiên bản hiện tại:** `v1.0.8` (Android 7.0+) — đang tích cực phát triển. Tải bản mới nhất tại mục [Releases](https://github.com/nguyenthanhloi0959-cmyk/CleanTuBer/releases/latest).

---

## ✨ Tính năng nổi bật
- **Phát video VOD chất lượng cao thật lên tới 4K60 (2160p60):**
  - Tự động phát tối ưu theo mạng (`Auto` ưu tiên tới **1440p60 SDR** trên Wi‑Fi; chọn **Chất lượng hình ảnh cao hơn** hoặc chọn tay lên tới **2160p60** nếu video gốc và phần cứng máy hỗ trợ).
  - Tối ưu phát 4K mượt mà với chunk `6 MB`, `MediaCodecAsynchronousQueueing` và bộ đệm `96 MB` (tự giảm còn `64 MB` trên máy ít RAM) ưu tiên thời gian để giữ hình–tiếng luôn đồng bộ.
  - Chỉ hiển thị và ưu tiên giải mã phần cứng (**VP9 / AV1 / H.264**), không ép giải mã phần mềm gây nóng/giật máy.
- **Live stream 1440p60 ổn định qua DASH động:**
  - Hiển thị đầy đủ các mức chất lượng thật ngay từ đầu (từ **1440p60** xuống 144p nếu phần cứng hỗ trợ), không phải chờ nạp manifest `Tự động` và không bị kẹt ở HLS 1080p60.
  - Tự động xác thực trước và **làm mới phiên `ei` trong suốt** khi gặp `HTTP 403` (áp dụng cho cả Live lẫn VOD) — không gây reload hay tụt chất lượng giữa chừng.
- **Hỗ trợ HDR (10-bit) an toàn:**
  - Công tắc bật/tắt HDR trong **Cài đặt** (mặc định tắt để ưu tiên SDR và tránh làm lệch màu giao diện app).
  - Tự động chuyển tạm sang SDR khi vào **cửa sổ nổi (PiP)** và khôi phục khi mở rộng lại.
- **Đề xuất thông minh hơn:**
  - Ghim **live stream của kênh đã đăng ký** lên đầu Trang chủ và tab Kênh đăng ký.
  - Chấm điểm cân bằng giữa độ mới, kênh đăng ký và lịch sử xem (xen kẽ đa dạng kênh, tránh video cũ chiếm đầu trang).
- **Giao diện Liquid Glass & thao tác mượt kiểu YouTube:**
  - **Splash animation Liquid Glass** riêng cho CleanTuber, tự động thích ứng nền Tối và Sáng.
  - Menu **Chất lượng video** gọn gàng (1 dòng cho mỗi nấc, hiển thị đúng độ phân giải/fps/HDR thực tế đang giải mã, hộp thoại căn giữa khi xoay ngang).
  - **Hiển thị mốc thời gian đích + độ lệch** (`49:26 +15s`) nổi theo ngón tay khi kéo thanh tua.
  - **Vuốt dọc từ dưới lên** khi xem toàn màn hình (hoặc bấm `^ Tiếp theo`) để mở dãy video đề xuất ngang **"Video khác"** có thumbnail, badge `TRỰC TIẾP`/thời lượng và avatar kênh.
  - Hiệu ứng **chạm đúp tua ±10s** hai bên với vòm ripple, 3 mũi tên chuyển động và tự cộng dồn (`10 giây → 20 giây`), không che vùng Play/Pause ở giữa.
  - **Khóa hướng dọc** ở các màn hình ngoài & lúc mở app; tự xoay dọc/ngang bình thường khi đang xem video.
  - Hỗ trợ **nghe nền** (kèm đầy đủ nút điều khiển Trước / Phát–Tạm dừng / Sau trên thanh thông báo), **PiP**, vuốt thu gọn mini-player, đăng nhập đồng bộ kênh đăng ký & lịch sử xem.
- **Hệ thống tự động cập nhật mượt mà:**
  - Tự quét bản mới ngầm sau khi kết thúc splash (không làm chậm lúc mở app), hỗ trợ cache **`ETag`** và **fallback web redirect** khi GitHub API bị giới hạn rate limit.
  - Không bật đè lên lúc đang xem video toàn màn hình hay PiP; mở trang GitHub Releases trên trình duyệt để tải APK an toàn.

## 📱 Tương thích thiết bị & Hệ điều hành
- **Hệ điều hành:** Chỉ hỗ trợ **Android 7.0 (API 24) trở lên** (mục tiêu Android 15 / API 35). Không hỗ trợ iOS/iPadOS, Windows hoặc macOS trực tiếp.
  - *Android 7.0–7.1:* Xem video/live cơ bản (chưa có PiP và blur nền GPU).
  - *Android 8.0–11:* Đầy đủ tính năng + PiP (giao diện kính bán trong suốt).
  - *Android 12–15+:* Trải nghiệm đầy đủ nhất (blur Liquid Glass thời gian thực, auto-PiP, chuẩn HDR API 34+).
- **Phần cứng khuyến nghị:**
  - RAM **≥ 4 GB** để xem 4K mượt.
  - 1440p60 / 4K60 yêu cầu máy có giải mã phần cứng **VP9** hoặc **AV1** (đa số chip tầm trung/cận cao cấp trở lên); máy cũ chỉ có H.264 sẽ tự giới hạn an toàn ở ≤ 1080p60.
  - Hỗ trợ mọi kiến trúc CPU Android phổ biến (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`).

## ⚠️ Lưu ý & Hạn chế hiện tại
- **Phạm vi thiết bị:** Hiện chỉ tối ưu cho **điện thoại Android** (chưa tối ưu cho Android TV / TV Box).
- **HDR 10-bit:** Chỉ khả dụng khi **cả màn hình lẫn hardware decoder** của máy đều hỗ trợ HDR10/HLG 10-bit.
- **Shorts:** Hiện chưa hỗ trợ trong bản này.
- **Khắc phục nhanh khi gặp lỗi tải:** Nếu video hoặc live gặp lỗi truy cập tạm thời từ YouTube, bạn hãy thử tải lại hoặc thoát ra bấm vào lại video.

## 🗺️ Lộ trình phát triển (Roadmap)
- [x] Mở khóa phát video VOD **1440p60 / 2160p60** thật kèm kiểm tra hardware decoder & tối ưu chống lệch tiếng–hình.
- [x] Mở khóa **Livestream 1440p60** qua live DASH động kèm tự làm mới phiên `ei` trong suốt.
- [x] Hỗ trợ **HDR 10-bit** an toàn (công tắc bật/tắt & tự chuyển SDR khi PiP).
- [x] Cải thiện đề xuất ưu tiên live kênh đã đăng ký & độ mới của video.
- [x] Hoàn thiện splash animation, mốc thời gian khi kéo tua, vuốt lên **"Video khác"** toàn màn hình & khóa hướng dọc ngoài trình phát.
- [x] Nâng cấp hệ thống tự động quét cập nhật mượt mà (ETag cache + fallback khi rate limit).
- [ ] Tối ưu sâu hơn cho điện thoại (quản lý tần số quét màn hình, cảnh báo nhiệt độ).
- [ ] Nghiên cứu hỗ trợ Android TV / TV Box.

---

## 🤝 Đóng góp & Phản hồi
Dự án vẫn đang được hoàn thiện mỗi ngày. Nếu bạn gặp lỗi trong quá trình sử dụng, vui lòng mở **Issue** trên GitHub kèm thông tin thiết bị và mô tả lỗi để mình sớm khắc phục nhé!

LH: nguyenthanhloi0959@gmail.com
