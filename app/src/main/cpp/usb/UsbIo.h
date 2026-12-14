#pragma once

// Thin wrapper over the Linux usbfs ioctls the audio driver needs. It is an
// interface so the driver can be run against a simulated device in tests.

#include <cstdint>
#include <string>

struct usbdevfs_urb;

class UsbIo {
public:
    virtual ~UsbIo() = default;

    // Name of the kernel driver bound to the interface ("" if none,
    // "usbfs" if another process holds it through usbfs).
    virtual std::string driverOf(int ifno) = 0;
    // Detaches whatever driver is bound and claims the interface.
    // Returns 0 or -errno.
    virtual int claim(int ifno) = 0;
    // Releases the interface; reattach asks the kernel to re-probe its own
    // drivers for it. Returns 0 or -errno.
    virtual int release(int ifno, bool reattach) = 0;
    virtual int setInterface(int ifno, int alt) = 0;
    // Control transfer on endpoint 0. Returns bytes transferred or -errno.
    virtual int control(uint8_t requestType, uint8_t request, uint16_t value, uint16_t index,
                        uint8_t* data, uint16_t length) = 0;
    // Kernel USB_SPEED_* value: 2 full, 3 high, 5+ super. 0 if unknown.
    virtual int speed() = 0;

    virtual int submit(usbdevfs_urb* urb) = 0;
    virtual int discard(usbdevfs_urb* urb) = 0;
    // Waits up to timeoutMs for a completed URB. Returns 0 and sets *urb,
    // -EAGAIN on timeout, -ENODEV if the device has gone.
    virtual int reap(usbdevfs_urb** urb, int timeoutMs) = 0;
};

// The real thing: fd is a usbfs file descriptor, e.g. from Android's
// UsbDeviceConnection.getFileDescriptor(). The fd is not owned.
class UsbfsIo : public UsbIo {
public:
    explicit UsbfsIo(int fd) : fd_(fd) {}
    std::string driverOf(int ifno) override;
    int claim(int ifno) override;
    int release(int ifno, bool reattach) override;
    int setInterface(int ifno, int alt) override;
    int control(uint8_t requestType, uint8_t request, uint16_t value, uint16_t index,
                uint8_t* data, uint16_t length) override;
    int speed() override;
    int submit(usbdevfs_urb* urb) override;
    int discard(usbdevfs_urb* urb) override;
    int reap(usbdevfs_urb** urb, int timeoutMs) override;

private:
    int fd_;
};
