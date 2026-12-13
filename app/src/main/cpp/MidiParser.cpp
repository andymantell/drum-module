#include "MidiParser.h"

int MidiParser::dataBytesFor(uint8_t status)
{
    switch (status & 0xF0) {
    case 0xC0: // program change
    case 0xD0: // channel pressure
        return 1;
    default:
        return 2;
    }
}

bool MidiParser::pushByte(uint8_t b)
{
    if (b >= 0xF8) // real-time messages can appear anywhere; ignore them
        return false;

    if (b & 0x80) { // status byte
        if (b == 0xF0) {
            inSysex_ = true;
            runningStatus_ = 0;
            return false;
        }
        inSysex_ = false;
        if (b >= 0xF0) { // other system common messages: drop, cancel running status
            runningStatus_ = 0;
            return false;
        }
        runningStatus_ = b;
        dataIndex_ = 0;
        return false;
    }

    // data byte
    if (inSysex_ || runningStatus_ == 0)
        return false;

    if (dataIndex_ == 0) {
        current_.status = runningStatus_;
        current_.data1 = b;
        current_.data2 = 0;
        if (dataBytesFor(runningStatus_) == 1) {
            dataIndex_ = 0;
            return true;
        }
        dataIndex_ = 1;
        return false;
    }

    current_.data2 = b;
    dataIndex_ = 0;
    return true;
}
