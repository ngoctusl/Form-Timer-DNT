# Form Timer - DNT (v1.0.09+10)

Ứng dụng Android (Flutter + Kotlin Native) giúp **tự động giả lập, hoàn thiện và gửi Google Form đúng khung giờ hàng ngày**:
- **Độ chính xác lịch tuyệt đối**: Dùng `AlarmManager.setAlarmClock` (mức ưu tiên báo thức cao nhất, vượt chế độ ngủ sâu Doze của Android/HyperOS), chống gửi trùng 2 lần/ngày (`last_run_date`), tự khôi phục lịch khi khởi động lại máy / đổi múi giờ / cấp lại quyền (`BootReceiver`), và tương thích đầy đủ Foreground Service `dataSync` trên Android 14/15.
- **Tab 1 — Biểu mẫu**: Hiển thị thời gian gửi kế tiếp + trạng thái quyền chạy ngầm, giả lập đủ loại câu hỏi (nhập chữ, đoạn văn, Radio, Dropdown, Checkbox), tự động lưu mượt (debounce 500ms) + nút Lưu thông tin, kiểm tra đủ trường bắt buộc, gửi ngay & kiểm tra trạng thái Form.
- **Tab 2 — Cài đặt**: Đăng nhập Google lưu Cookie phiên, dán link tự động tải & giả lập Form mới, thông báo giọng nói tiếng Việt (chọn giọng, tốc độ, nội dung tự nhập, âm lượng & tự trả về mức cũ), đặt lịch gửi hàng ngày, và trung tâm 6 quyền chạy ngầm (bao gồm nút mở thẳng mục Tiết kiệm pin HyperOS/MIUI + Tự khởi chạy + Màn hình khóa).
- **Tab 3 — Xác thực**: Bằng chứng xác nhận 3 lớp từ máy chủ Google Forms, chạm để xem chi tiết biên nhận gốc.
- **Tab 4 — Thông báo**: Ghi lại toàn bộ thao tác thành công, cảnh báo và lỗi hệ thống kèm nút sao chép nhanh nhật ký sửa lỗi.

## Build APK trên GitHub Actions
Đẩy thư mục `Form-Timer-DNT` lên GitHub -> tab **Actions** -> workflow **Build Form Timer - DNT APK** tự chạy và xuất file `Form-Timer-DNT-v1.0.09-release.apk` ở cả **Artifacts** lẫn **GitHub Releases**.
