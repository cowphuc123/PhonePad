# Đăng PhonePad lên CH Play

App Android có 2 bản (flavor trong `android/app/build.gradle.kts`):

| | `github` | `play` |
|---|---|---|
| Mã gói | `com.phonepad.app` (giữ như cũ để máy đang cài cập nhật được) | `io.github.cowphuc123.phonepad` |
| Tự cập nhật từ GitHub | có (`src/github/`: `Updater.kt`, quyền `REQUEST_INSTALL_PACKAGES`) | **không** (`src/play/Updater.kt` rỗng) – CH Play cấm app tự cài APK |
| Khoá ký | khoá debug của máy build (như các bản trước) | upload key `%USERPROFILE%\.phonepad\` |
| File | `.apk` trên GitHub Releases | `.aab` tải lên Play Console |

Hai bản có mã gói khác nhau nên cài song song được; dữ liệu (khoá ghép PIN) không dùng chung.

## Build

```
powershell -ExecutionPolicy Bypass -File tools\make_release.ps1 -Play
```
Ra `dist\PhonePad-Play-v<ver>.aab` (cùng exe + APK GitHub như mọi lần). Mỗi lần gửi CH Play phải tăng
`versionCode` trong `build.gradle.kts` (CH Play từ chối số đã dùng).

## Upload key – ĐỌC KỸ

- Nằm ở `%USERPROFILE%\.phonepad\phonepad-upload.jks`, mật khẩu trong `keystore.properties` cùng thư mục.
  Cả hai **ngoài thư mục dự án**, không bao giờ commit.
- **Sao lưu thư mục `.phonepad`** sang chỗ an toàn (USB, ổ đám mây có mật khẩu mạnh). Mất khoá thì không gửi
  được bản cập nhật cho tới khi Google đặt lại upload key (Play Console → Kiểm tra và phát hành → Thiết lập →
  Tính toàn vẹn của ứng dụng → yêu cầu đặt lại; mất vài ngày).
- Lần đầu tải AAB lên, chọn **Play App Signing** (Google giữ khoá ký app thật; khoá của bạn chỉ để tải lên).

## Điền Play Console

**Chính sách quyền riêng tư:** link tới `PRIVACY.md` sau khi đã đẩy lên GitHub:
`https://github.com/cowphuc123/PhonePad/blob/main/PRIVACY.md`

**An toàn dữ liệu (Data safety):**
- *App có thu thập hoặc chia sẻ dữ liệu người dùng không?* → **Không**. Lý do: dữ liệu (tên máy, mã thiết bị
  ngẫu nhiên, nút bấm) chỉ đi tới máy tính của chính người dùng trong mạng nội bộ, do người dùng chọn và ghép
  bằng PIN; nhà phát triển và bên thứ ba không nhận gì. Đọc lại định nghĩa "thu thập" trong trợ giúp của
  Google trước khi gửi, vì cách hiểu có thể thay đổi.
- Có mã hoá khi truyền không: nút bấm có chữ ký nhưng không mã hoá, hình không mã hoá → trả lời theo đúng
  thực tế nếu Google hỏi.

**Quyền truy cập ứng dụng (App access)** → "Một số chức năng bị hạn chế", dán hướng dẫn cho người duyệt:

> PhonePad is a gamepad for a Windows PC and needs the free companion program on the PC.
> 1. On a Windows 10/11 PC, download PhonePad-PC-v<ver>.exe from https://github.com/cowphuc123/PhonePad/releases/latest and run it (allow it on Private networks when the firewall asks).
> 2. Connect the phone to the same Wi-Fi. Open the app: it lists the PC automatically (or type the IP shown in the PhonePad window).
> 3. Tap the PC, enter the 6-digit PIN shown in the PhonePad window on the PC, next to "Pair a phone" (the window language can be changed at the top right).
> 4. The controller screen appears. Buttons send keyboard keys / an Xbox-360-style virtual controller to the PC; the 📺 button shows the PC screen.
> Demo video: <link video>

Nên quay **một video ngắn** (điện thoại + màn hình máy tính) và đưa link vào hướng dẫn: người duyệt thường
không tự dựng được máy tính Windows, thiếu video dễ bị từ chối vì "không dùng được".

**Các mục khác:** Quảng cáo → không. Đối tượng → 13+ (hoặc 18+). Xếp hạng nội dung (IARC) → công cụ, không
bạo lực / không nội dung người dùng tạo / không mua bán. Danh mục: Công cụ (Tools).

**Trang cửa hàng:** chữ soạn sẵn cho 12 ngôn ngữ ở [STORE_LISTING.md](STORE_LISTING.md); icon 512×512, ảnh bìa 1024×500, ≥ 2 ảnh chụp màn hình điện thoại (ngang được).
Không dùng chữ / logo "Xbox" trong tên, icon, ảnh bìa; trong mô tả viết "tay cầm ảo kiểu Xbox 360 (XInput)".

## Tài khoản cá nhân mới: thử nghiệm kín 12 người × 14 ngày

Tạo track **Thử nghiệm kín (Closed testing)**, thêm email ≥ 12 người thử, gửi họ link tham gia; giữ đủ 12
người tham gia liên tục 14 ngày rồi mới bấm xin đăng chính thức (Production).

## Khi nâng `targetSdk` lần sau

- API 36 (hiện tại): app tràn viền (`MainActivity` tự chừa chỗ thanh hệ thống); trên máy tính bảng / máy gập
  Android bỏ qua khoá màn hình ngang – màn chơi tự căn lại hình khi xoay, trình sửa không bắt xoay ngang.
- API 37 (dự kiến bắt buộc khoảng 8/2027): kết nối mạng nội bộ cần quyền `ACCESS_LOCAL_NETWORK` hỏi người
  dùng lúc chạy – phải thêm trước khi nâng.
