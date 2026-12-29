# CleanTuBer

**CleanTuBer** là ứng dụng xem video trên điện thoại Android, tập trung vào trải nghiệm gọn nhẹ, mượt mà.

> **Phiên bản hiện tại:** `v1.0.7` (Android Phone) — đang tích cực phát triển. Tải bản mới nhất tại mục [Releases](https://github.com/nguyenthanhloi0959-cmyk/CleanTuBer/releases/latest).

---

## ✨ Tính năng nổi bật
- **Phát video chất lượng cao thật lên tới 4K60 (2160p60):**
  - Chế độ Tự động (Auto) ưu tiên tối đa **1440p60 SDR**; có thể chọn tay lên **2160p60** nếu video gốc và phần cứng máy hỗ trợ.
  - Chỉ hiển thị và ưu tiên giải mã phần cứng (**VP9 / AV1 / H.264**), không ép giải mã phần mềm gây nóng/giật máy ở 2K/4K.
- **Hỗ trợ HDR (10-bit) an toàn:**
  - Có công tắc bật/tắt HDR trong **Cài đặt** (mặc định tắt để ưu tiên SDR và tránh làm lệch màu giao diện app).
  - Tự động chuyển tạm sang SDR khi vào **cửa sổ nổi (PiP)** và khôi phục khi mở rộng lại.
- **Giao diện & thao tác kiểu YouTube:**
  - Menu **Chất lượng video** gọn gàng (1 dòng cho mỗi nấc, hiển thị đúng độ phân giải/fps/HDR thực tế đang phát, hộp thoại căn giữa khi xoay ngang).
  - Hiệu ứng **chạm đúp tua ±10s** hai bên với vòm ripple, 3 mũi tên chuyển động và tự cộng dồn (`10 giây → 20 giây`), không che vùng Play/Pause ở giữa.
  - Hỗ trợ **nghe nền (tắt video track để tiết kiệm pin/data)**, **PiP**, vuốt thu gọn mini-player, đăng nhập đồng bộ kênh đăng ký & lịch sử xem.
- **Cơ chế phát ổn định & tự phục hồi:**
  - Tự động hạ nấc hoặc đổi nguồn dự phòng khi mạng yếu, drop frame cao, lỗi decoder hoặc gặp lỗi HTTP `403`/`429`.
- **Tự động kiểm tra cập nhật** trực tiếp từ GitHub Releases.

## ⚠️ Lưu ý & Hạn chế hiện tại
- **Phạm vi thiết bị:** Hiện chỉ tối ưu cho **điện thoại Android** (chưa hỗ trợ Android TV / TV Box).
- **HDR 10-bit:** Chỉ khả dụng khi **cả màn hình lẫn hardware decoder** của máy đều hỗ trợ HDR10/HLG 10-bit.
- **Livestream:** Đang dùng luồng adaptive mặc định (chưa hoàn thiện nhánh DASH 1440p60 riêng).
- **Shorts:** Hiện chưa hỗ trợ trong bản này.
- **Khắc phục nhanh khi gặp lỗi tải:** Nếu video bị xoay vòng lâu hoặc lỗi truy cập tạm thời, bạn hãy thử tải lại hoặc thoát ra bấm vào lại video.

## 🗺️ Lộ trình phát triển (Roadmap)
- [x] Mở khóa phát video VOD **1440p60 / 2160p60** thật kèm kiểm tra hardware decoder.
- [x] Hỗ trợ **HDR 10-bit** an toàn (công tắc bật/tắt & tự chuyển SDR khi PiP).
- [x] Làm lại menu Chất lượng video và hiệu ứng chạm đúp tua ±10s kiểu YouTube.
- [ ] Tối ưu riêng cho điện thoại (quản lý trần chất lượng mạng, tần số quét màn hình, cảnh báo nhiệt độ).
- [ ] Mở khóa **Livestream 1440p60** qua DASH (`.mpd`) kèm khóa track chọn tay.
- [ ] Nghiên cứu hỗ trợ Android TV / TV Box.

---

## 🤝 Đóng góp & Phản hồi
Dự án vẫn đang được hoàn thiện mỗi ngày. Nếu bạn gặp lỗi trong quá trình sử dụng, vui lòng mở **Issue** trên GitHub kèm thông tin thiết bị và mô tả lỗi để mình sớm khắc phục nhé!
LH: nguyenthanhloi0959@gmail.com
