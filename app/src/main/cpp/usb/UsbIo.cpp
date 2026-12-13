#include "UsbIo.h"

#include <cerrno>
#include <cstring>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <sys/ioctl.h>

std::string UsbfsIo::driverOf(int ifno)
{
    usbdevfs_getdriver gd {};
    gd.interface = unsigned(ifno);
    if (ioctl(fd_, USBDEVFS_GETDRIVER, &gd) != 0)
        return ""; // ENODATA: nothing bound
    gd.driver[USBDEVFS_MAXDRIVERNAME] = 0;
    return gd.driver;
}

int UsbfsIo::claim(int ifno)
{
    // Atomic "detach whatever is bound, then claim" (Linux 3.7+).
    usbdevfs_disconnect_claim dc {};
    dc.interface = unsigned(ifno);
    dc.flags = 0;
    if (ioctl(fd_, USBDEVFS_DISCONNECT_CLAIM, &dc) == 0)
        return 0;
    const int firstErr = errno;

    // Older two-step form.
    usbdevfs_ioctl cmd {};
    cmd.ifno = ifno;
    cmd.ioctl_code = USBDEVFS_DISCONNECT;
    cmd.data = nullptr;
    ioctl(fd_, USBDEVFS_IOCTL, &cmd); // ENODATA if nothing was bound: fine
    unsigned int n = unsigned(ifno);
    if (ioctl(fd_, USBDEVFS_CLAIMINTERFACE, &n) == 0)
        return 0;
    return -(errno ? errno : firstErr);
}

int UsbfsIo::release(int ifno, bool reattach)
{
    unsigned int n = unsigned(ifno);
    int r = ioctl(fd_, USBDEVFS_RELEASEINTERFACE, &n) == 0 ? 0 : -errno;
    if (reattach) {
        usbdevfs_ioctl cmd {};
        cmd.ifno = ifno;
        cmd.ioctl_code = USBDEVFS_CONNECT;
        cmd.data = nullptr;
        ioctl(fd_, USBDEVFS_IOCTL, &cmd);
    }
    return r;
}

int UsbfsIo::setInterface(int ifno, int alt)
{
    usbdevfs_setinterface si {};
    si.interface = unsigned(ifno);
    si.altsetting = unsigned(alt);
    return ioctl(fd_, USBDEVFS_SETINTERFACE, &si) == 0 ? 0 : -errno;
}

int UsbfsIo::control(uint8_t requestType, uint8_t request, uint16_t value, uint16_t index,
                     uint8_t* data, uint16_t length)
{
    usbdevfs_ctrltransfer ct {};
    ct.bRequestType = requestType;
    ct.bRequest = request;
    ct.wValue = value;
    ct.wIndex = index;
    ct.wLength = length;
    ct.timeout = 500; // ms
    ct.data = data;
    const int r = ioctl(fd_, USBDEVFS_CONTROL, &ct);
    return r >= 0 ? r : -errno;
}

int UsbfsIo::speed()
{
    const int r = ioctl(fd_, USBDEVFS_GET_SPEED, nullptr);
    return r > 0 ? r : 0;
}

int UsbfsIo::submit(usbdevfs_urb* urb)
{
    return ioctl(fd_, USBDEVFS_SUBMITURB, urb) == 0 ? 0 : -errno;
}

int UsbfsIo::discard(usbdevfs_urb* urb)
{
    return ioctl(fd_, USBDEVFS_DISCARDURB, urb) == 0 ? 0 : -errno;
}

int UsbfsIo::reap(usbdevfs_urb** urb, int timeoutMs)
{
    for (int attempt = 0; attempt < 2; ++attempt) {
        void* p = nullptr;
        if (ioctl(fd_, USBDEVFS_REAPURBNDELAY, &p) == 0) {
            *urb = static_cast<usbdevfs_urb*>(p);
            return 0;
        }
        if (errno != EAGAIN)
            return errno == EINTR ? -EAGAIN : -errno;
        if (attempt == 1 || timeoutMs <= 0)
            break;
        // usbfs reports "a URB can be reaped" as writable.
        pollfd pfd { fd_, POLLOUT, 0 };
        const int pr = poll(&pfd, 1, timeoutMs);
        if (pr <= 0)
            return -EAGAIN;
        if ((pfd.revents & (POLLERR | POLLHUP)) && !(pfd.revents & POLLOUT)) {
            // Disconnected. A final reap attempt tells us for sure.
            void* q = nullptr;
            if (ioctl(fd_, USBDEVFS_REAPURBNDELAY, &q) == 0) {
                *urb = static_cast<usbdevfs_urb*>(q);
                return 0;
            }
            return errno == EAGAIN ? -ENODEV : -errno;
        }
    }
    return -EAGAIN;
}
