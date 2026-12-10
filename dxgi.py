"""Hỏi Windows (DXGI) xem GPU nào đang vẽ màn hình chính, để ffmpeg chụp đúng GPU đó.

Máy chỉ có NVIDIA / AMD, laptop hai GPU, máy nhiều màn hình đều khác nhau: ddagrab chạy trên GPU không gắn
màn hình thì báo "Failed to enumerate DXGI output". Số thứ tự ở đây trùng với "d3d11va=dx:<số>" của ffmpeg.
"""
import ctypes
import os
import uuid
from ctypes import wintypes

# Laptop hai GPU: chương trình bị ép chạy bằng NVIDIA (biến này do app khác đặt rồi truyền xuống, hoặc cài đặt
# chung của NVIDIA) thì Windows nói dối là màn hình gắn vào NVIDIA, và ffmpeg không chụp được ("Selected output not
# supported"). 0x800000000 = xin GPU tiết kiệm điện -> thấy đúng GPU đang vẽ màn hình. ffmpeg thừa hưởng biến này.
# Phải đặt trước khi nạp dxgi.dll; máy một GPU không bị ảnh hưởng.
os.environ["SHIM_MCCOMPAT"] = "0x800000000"

INTEL, NVIDIA, AMD = 0x8086, 0x10DE, 0x1002


class _AdapterDesc(ctypes.Structure):
    _fields_ = [("Description", ctypes.c_wchar * 128), ("VendorId", wintypes.UINT), ("DeviceId", wintypes.UINT),
                ("SubSysId", wintypes.UINT), ("Revision", wintypes.UINT), ("VideoMemory", ctypes.c_size_t),
                ("SystemMemory", ctypes.c_size_t), ("SharedMemory", ctypes.c_size_t), ("Luid", ctypes.c_int64)]


class _OutputDesc(ctypes.Structure):
    _fields_ = [("DeviceName", ctypes.c_wchar * 32), ("Rect", wintypes.RECT), ("Attached", wintypes.BOOL),
                ("Rotation", wintypes.UINT), ("Monitor", wintypes.HMONITOR)]


def _call(obj, index, *args):
    """Gọi hàm thứ index trong bảng hàm ảo của đối tượng COM."""
    fn = ctypes.cast(obj, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p)))[0][index]
    return ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, *[type(a) for a in args])(fn)(obj, *args)


def _children(obj, index):
    """Các đối tượng con (EnumAdapters / EnumOutputs), nhớ Release từng cái."""
    i = 0
    while True:
        child = ctypes.c_void_p()
        if _call(obj, index, wintypes.UINT(i), ctypes.pointer(child)) != 0:
            return
        try:
            yield i, child
        finally:
            _call(child, 2)
        i += 1


def adapters():
    """[(số thứ tự GPU, hãng, [(số màn hình, (trái, trên, phải, dưới))])]; [] nếu không hỏi được."""
    out = []
    try:
        iid = ctypes.create_string_buffer(uuid.UUID("770aae78-f26f-4dba-a829-253c83d1b387").bytes_le, 16)
        factory = ctypes.c_void_p()
        if ctypes.WinDLL("dxgi").CreateDXGIFactory1(iid, ctypes.byref(factory)) != 0:
            return out
        try:
            for i, ad in _children(factory, 7):
                desc = _AdapterDesc()
                _call(ad, 8, ctypes.pointer(desc))
                screens = []
                for k, o in _children(ad, 7):
                    od = _OutputDesc()
                    _call(o, 7, ctypes.pointer(od))
                    if od.Attached:
                        screens.append((k, (od.Rect.left, od.Rect.top, od.Rect.right, od.Rect.bottom)))
                out.append((i, desc.VendorId, screens))
        finally:
            _call(factory, 2)
    except Exception:
        pass
    return out


def primary(found=None):
    """(số thứ tự GPU, số màn hình, hãng) của màn hình chính; không rõ thì (0, 0, 0)."""
    for i, vendor, screens in adapters() if found is None else found:
        for k, (left, top, _r, _b) in screens:
            if left == 0 and top == 0:
                return i, k, vendor
    return 0, 0, 0
