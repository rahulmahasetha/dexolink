#import <Foundation/Foundation.h>
#import <AppKit/AppKit.h>
#import <CoreText/CoreText.h>
#import <CoreMediaIO/CMIOHardwarePlugIn.h>
#import <CoreMediaIO/CMIOSampleBuffer.h>
#import <CoreVideo/CoreVideo.h>
#import <CoreGraphics/CoreGraphics.h>
#import <sys/mman.h>
#import <sys/stat.h>
#import <fcntl.h>
#import <unistd.h>

#define DEXOLINK_CAMERA_SHM_NAME "/dexolink_camera_shm"
#define DEXOLINK_CAMERA_MAGIC 0x4445584F // 'DEXO'
#define DEXOLINK_CAM_WIDTH 1280
#define DEXOLINK_CAM_HEIGHT 720
#define DEXOLINK_CAM_FPS 30.0

typedef struct {
    uint32_t magic;
    uint32_t version;
    uint32_t width;
    uint32_t height;
    uint32_t stride;
    uint64_t sequenceNumber;
    uint64_t timestampNs;
    uint32_t isLive;
    uint32_t dataSize;
} DexoCameraShmHeader;

static CMIOObjectID gPlugInObjectID = 0;
static CMIOObjectID gDeviceObjectID = 0;
static CMIOObjectID gStreamObjectID = 0;
static ULONG gRefCount = 1;

static dispatch_queue_t gStreamQueue = NULL;
static dispatch_source_t gStreamTimer = NULL;
static CMSimpleQueueRef gBufferQueue = NULL;
static CMIODeviceStreamQueueAlteredProc gQueueAlteredProc = NULL;
static void* gQueueAlteredRefCon = NULL;

static int gShmFd = -1;
static DexoCameraShmHeader* gShmHeader = NULL;
static size_t gShmSize = 0;
static uint64_t gFrameCount = 0;

static CVPixelBufferPoolRef gPixelBufferPool = NULL;
static CMVideoFormatDescriptionRef gFormatDescription = NULL;

// Helper: Ensure shared memory is mapped
static void MapSharedMemoryIfNeeded(void) {
    if (gShmHeader != NULL) return;
    gShmFd = shm_open(DEXOLINK_CAMERA_SHM_NAME, O_RDWR, 0666);
    if (gShmFd < 0) {
        gShmFd = shm_open(DEXOLINK_CAMERA_SHM_NAME, O_RDONLY, 0666);
    }
    if (gShmFd >= 0) {
        struct stat sb;
        if (fstat(gShmFd, &sb) == 0 && sb.st_size > (off_t)sizeof(DexoCameraShmHeader)) {
            gShmSize = (size_t)sb.st_size;
            void* ptr = mmap(NULL, gShmSize, PROT_READ, MAP_SHARED, gShmFd, 0);
            if (ptr != MAP_FAILED) {
                gShmHeader = (DexoCameraShmHeader*)ptr;
            }
        }
    }
}

// Draw Standby Frame ("DexoLink Camera • Waiting for Phone Connection")
static void RenderStandbyFrame(uint8_t* dest, int width, int height, int stride, uint64_t frameIdx) {
    CGColorSpaceRef colorSpace = CGColorSpaceCreateDeviceRGB();
    CGContextRef ctx = CGBitmapContextCreate(dest, width, height, 8, stride, colorSpace,
                                             kCGBitmapByteOrder32Little | kCGImageAlphaPremultipliedFirst);
    if (ctx) {
        // Dark metallic gradient background
        CGFloat colors[] = {
            0.06f, 0.08f, 0.12f, 1.0f,
            0.12f, 0.15f, 0.22f, 1.0f
        };
        CGGradientRef gradient = CGGradientCreateWithColorComponents(colorSpace, colors, NULL, 2);
        CGContextDrawLinearGradient(ctx, gradient, CGPointMake(0, 0), CGPointMake(0, height), 0);
        CGGradientRelease(gradient);

        // Subtle pulsing ring
        float pulse = 0.5f + 0.5f * sinf((float)frameIdx * 0.1f);
        CGContextSetRGBStrokeColor(ctx, 0.0f, 0.4f + 0.3f * pulse, 1.0f, 0.8f);
        CGContextSetLineWidth(ctx, 4.0f);
        CGContextStrokeEllipseInRect(ctx, CGRectMake(width / 2.0f - 60.0f, height / 2.0f + 20.0f, 120.0f, 120.0f));

        // Camera aperture circle in center
        CGContextSetRGBFillColor(ctx, 0.0f, 0.5f, 1.0f, 0.9f);
        CGContextFillEllipseInRect(ctx, CGRectMake(width / 2.0f - 24.0f, height / 2.0f + 56.0f, 48.0f, 48.0f));
        CGContextSetRGBFillColor(ctx, 1.0f, 1.0f, 1.0f, 1.0f);
        CGContextFillEllipseInRect(ctx, CGRectMake(width / 2.0f - 10.0f, height / 2.0f + 70.0f, 20.0f, 20.0f));

        // Texts
        CTFontRef fontTitle = CTFontCreateWithName(CFSTR("HelveticaNeue-Bold"), 34.0f, NULL);
        NSDictionary* titleAttrs = @{
            (__bridge id)kCTFontAttributeName: (__bridge id)fontTitle,
            (__bridge id)kCTForegroundColorAttributeName: (__bridge id)[NSColor whiteColor].CGColor
        };
        CFAttributedStringRef attrTitle = CFAttributedStringCreate(kCFAllocatorDefault, CFSTR("DexoLink Camera"), (__bridge CFDictionaryRef)titleAttrs);
        CTLineRef lineTitle = CTLineCreateWithAttributedString(attrTitle);
        CGContextSetTextPosition(ctx, width / 2.0f - 140.0f, height / 2.0f - 40.0f);
        CTLineDraw(lineTitle, ctx);
        CFRelease(lineTitle);
        CFRelease(attrTitle);
        CFRelease(fontTitle);

        CTFontRef fontSub = CTFontCreateWithName(CFSTR("HelveticaNeue-Medium"), 18.0f, NULL);
        NSDictionary* subAttrs = @{
            (__bridge id)kCTFontAttributeName: (__bridge id)fontSub,
            (__bridge id)kCTForegroundColorAttributeName: (__bridge id)[NSColor colorWithCalibratedWhite:0.75f alpha:1.0f].CGColor
        };
        CFAttributedStringRef attrSub = CFAttributedStringCreate(kCFAllocatorDefault, CFSTR("Connect phone in DexoLink app to stream HD video"), (__bridge CFDictionaryRef)subAttrs);
        CTLineRef lineSub = CTLineCreateWithAttributedString(attrSub);
        CGContextSetTextPosition(ctx, width / 2.0f - 200.0f, height / 2.0f - 75.0f);
        CTLineDraw(lineSub, ctx);
        CFRelease(lineSub);
        CFRelease(attrSub);
        CFRelease(fontSub);

        CGContextRelease(ctx);
    }
    CGColorSpaceRelease(colorSpace);
}

// Timer Tick: pushes CMSampleBuffer to Google Meet / Zoom / Teams
static void StreamTimerTick(void) {
    if (!gBufferQueue) return;

    MapSharedMemoryIfNeeded();

    CVPixelBufferRef pixelBuffer = NULL;
    CVReturn cvRet = CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, gPixelBufferPool, &pixelBuffer);
    if (cvRet != kCVReturnSuccess || !pixelBuffer) return;

    CVPixelBufferLockBaseAddress(pixelBuffer, 0);
    uint8_t* dest = (uint8_t*)CVPixelBufferGetBaseAddress(pixelBuffer);
    size_t destBytesPerRow = CVPixelBufferGetBytesPerRow(pixelBuffer);

    gFrameCount++;

    BOOL wroteLiveFrame = NO;
    if (gShmHeader && gShmHeader->magic == DEXOLINK_CAMERA_MAGIC && gShmHeader->isLive == 1) {
        uint32_t srcW = gShmHeader->width;
        uint32_t srcH = gShmHeader->height;
        uint32_t srcStride = gShmHeader->stride;
        const uint8_t* srcPixels = ((const uint8_t*)gShmHeader) + sizeof(DexoCameraShmHeader);

        if (srcW == DEXOLINK_CAM_WIDTH && srcH == DEXOLINK_CAM_HEIGHT) {
            for (size_t y = 0; y < DEXOLINK_CAM_HEIGHT; y++) {
                memcpy(dest + (y * destBytesPerRow), srcPixels + (y * srcStride), DEXOLINK_CAM_WIDTH * 4);
            }
            wroteLiveFrame = YES;
        }
    }

    if (!wroteLiveFrame) {
        RenderStandbyFrame(dest, DEXOLINK_CAM_WIDTH, DEXOLINK_CAM_HEIGHT, (int)destBytesPerRow, gFrameCount);
    }

    CVPixelBufferUnlockBaseAddress(pixelBuffer, 0);

    CMSampleTimingInfo timing = {
        .duration = CMTimeMake(1, (int32_t)DEXOLINK_CAM_FPS),
        .presentationTimeStamp = CMTimeMake((int64_t)gFrameCount, (int32_t)DEXOLINK_CAM_FPS),
        .decodeTimeStamp = kCMTimeInvalid
    };

    CMSampleBufferRef sampleBuffer = NULL;
    OSStatus err = CMSampleBufferCreateReadyWithImageBuffer(kCFAllocatorDefault, pixelBuffer, gFormatDescription, &timing, &sampleBuffer);
    CVPixelBufferRelease(pixelBuffer);

    if (err == noErr && sampleBuffer) {
        if (CMSimpleQueueGetCount(gBufferQueue) < CMSimpleQueueGetCapacity(gBufferQueue)) {
            CMSimpleQueueEnqueue(gBufferQueue, sampleBuffer);
            if (gQueueAlteredProc) {
                gQueueAlteredProc(gStreamObjectID, sampleBuffer, gQueueAlteredRefCon);
            }
        } else {
            CFRelease(sampleBuffer);
        }
    }
}

// MARK: - CMIO Hardware Plug-In Interface Implementations

static HRESULT PlugIn_QueryInterface(void* self, REFIID uuid, LPVOID* interface) {
    if (!interface) return E_POINTER;
    CFUUIDRef req = CFUUIDCreateFromUUIDBytes(kCFAllocatorDefault, uuid);
    if (CFEqual(req, kCMIOHardwarePlugInInterfaceID) || CFEqual(req, CFUUIDGetConstantUUIDWithBytes(NULL, 0,0,0,0,0,0,0,0,0xC0,0,0,0,0,0,0,0x46))) {
        *interface = self;
        gRefCount++;
        CFRelease(req);
        return S_OK;
    }
    CFRelease(req);
    *interface = NULL;
    return E_NOINTERFACE;
}

static ULONG PlugIn_AddRef(void* self) {
    return ++gRefCount;
}

static ULONG PlugIn_Release(void* self) {
    if (--gRefCount == 0) return 0;
    return gRefCount;
}

static OSStatus PlugIn_Initialize(CMIOHardwarePlugInRef self) {
    return noErr;
}

#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
static OSStatus PlugIn_InitializeWithObjectID(CMIOHardwarePlugInRef self, CMIOObjectID objectID) {
    gPlugInObjectID = objectID;

    // Create pixel buffer pool for 1280x720 32BGRA
    NSDictionary* poolAttrs = @{ (id)kCVPixelBufferPoolMinimumBufferCountKey: @6 };
    NSDictionary* pbAttrs = @{
        (id)kCVPixelBufferPixelFormatTypeKey: @(kCVPixelFormatType_32BGRA),
        (id)kCVPixelBufferWidthKey: @(DEXOLINK_CAM_WIDTH),
        (id)kCVPixelBufferHeightKey: @(DEXOLINK_CAM_HEIGHT),
        (id)kCVPixelBufferIOSurfacePropertiesKey: @{}
    };
    CVPixelBufferPoolCreate(kCFAllocatorDefault, (__bridge CFDictionaryRef)poolAttrs, (__bridge CFDictionaryRef)pbAttrs, &gPixelBufferPool);

    CMVideoFormatDescriptionCreate(kCFAllocatorDefault, kCVPixelFormatType_32BGRA, DEXOLINK_CAM_WIDTH, DEXOLINK_CAM_HEIGHT, NULL, &gFormatDescription);

    // Create CMIODevice and CMIOStream
    OSStatus err = CMIOObjectCreate(self, gPlugInObjectID, kCMIODeviceClassID, &gDeviceObjectID);
    if (err == noErr) {
        err = CMIOObjectCreate(self, gDeviceObjectID, kCMIOStreamClassID, &gStreamObjectID);
        if (err == noErr) {
            CMIOObjectID published[1] = { gDeviceObjectID };
            CMIOObjectsPublishedAndDied(self, gPlugInObjectID, 1, published, 0, NULL);
        }
    }

    return noErr;
}
#pragma clang diagnostic pop

static OSStatus PlugIn_Teardown(CMIOHardwarePlugInRef self) {
    if (gShmHeader && gShmSize > 0) {
        munmap(gShmHeader, gShmSize);
        gShmHeader = NULL;
    }
    if (gShmFd >= 0) {
        close(gShmFd);
        gShmFd = -1;
    }
    if (gPixelBufferPool) {
        CVPixelBufferPoolRelease(gPixelBufferPool);
        gPixelBufferPool = NULL;
    }
    if (gFormatDescription) {
        CFRelease(gFormatDescription);
        gFormatDescription = NULL;
    }
    return noErr;
}

static void PlugIn_ObjectShow(CMIOHardwarePlugInRef self, CMIOObjectID objectID) {}

static Boolean PlugIn_ObjectHasProperty(CMIOHardwarePlugInRef self, CMIOObjectID objectID, const CMIOObjectPropertyAddress* address) {
    if (objectID == gPlugInObjectID) {
        switch (address->mSelector) {
            case kCMIOObjectPropertyName:
            case kCMIOObjectPropertyManufacturer:
            case kCMIOObjectPropertyOwnedObjects:
                return true;
        }
    } else if (objectID == gDeviceObjectID) {
        switch (address->mSelector) {
            case kCMIOObjectPropertyName:
            case kCMIOObjectPropertyManufacturer:
            case kCMIODevicePropertyDeviceUID:
            case kCMIODevicePropertyModelUID:
            case kCMIODevicePropertyTransportType:
            case kCMIODevicePropertyDeviceIsAlive:
            case kCMIODevicePropertyDeviceIsRunning:
            case kCMIODevicePropertyDeviceCanBeDefaultDevice:
            case kCMIODevicePropertyStreams:
            case kCMIOObjectPropertyOwnedObjects:
                return true;
        }
    } else if (objectID == gStreamObjectID) {
        switch (address->mSelector) {
            case kCMIOObjectPropertyName:
            case kCMIOStreamPropertyDirection:
            case kCMIOStreamPropertyTerminalType:
            case kCMIOStreamPropertyStartingChannel:
            case kCMIOStreamPropertyFormatDescription:
            case kCMIOStreamPropertyFormatDescriptions:
            case kCMIOStreamPropertyFrameRate:
            case kCMIOStreamPropertyFrameRates:
            case kCMIOStreamPropertyFrameRateRanges:
                return true;
        }
    }
    return false;
}

static OSStatus PlugIn_ObjectIsPropertySettable(CMIOHardwarePlugInRef self, CMIOObjectID objectID, const CMIOObjectPropertyAddress* address, Boolean* isSettable) {
    if (isSettable) *isSettable = false;
    return noErr;
}

static OSStatus PlugIn_ObjectGetPropertyDataSize(CMIOHardwarePlugInRef self, CMIOObjectID objectID, const CMIOObjectPropertyAddress* address,
                                                 UInt32 qualifierDataSize, const void* qualifierData, UInt32* dataSize) {
    if (!dataSize) return -50; // paramErr

    if (objectID == gPlugInObjectID || objectID == gDeviceObjectID || objectID == gStreamObjectID) {
        switch (address->mSelector) {
            case kCMIOObjectPropertyName:
            case kCMIOObjectPropertyManufacturer:
            case kCMIODevicePropertyDeviceUID:
            case kCMIODevicePropertyModelUID:
                *dataSize = sizeof(CFStringRef);
                return noErr;
            case kCMIODevicePropertyTransportType:
            case kCMIODevicePropertyDeviceIsAlive:
            case kCMIODevicePropertyDeviceIsRunning:
            case kCMIODevicePropertyDeviceCanBeDefaultDevice:
            case kCMIOStreamPropertyDirection:
            case kCMIOStreamPropertyTerminalType:
            case kCMIOStreamPropertyStartingChannel:
                *dataSize = sizeof(UInt32);
                return noErr;
            case kCMIODevicePropertyStreams:
            case kCMIOObjectPropertyOwnedObjects:
                *dataSize = sizeof(CMIOObjectID);
                return noErr;
            case kCMIOStreamPropertyFormatDescription:
                *dataSize = sizeof(CMFormatDescriptionRef);
                return noErr;
            case kCMIOStreamPropertyFormatDescriptions:
                *dataSize = sizeof(CFArrayRef);
                return noErr;
            case kCMIOStreamPropertyFrameRate:
                *dataSize = sizeof(Float64);
                return noErr;
            case kCMIOStreamPropertyFrameRates:
                *dataSize = sizeof(Float64);
                return noErr;
            case kCMIOStreamPropertyFrameRateRanges:
                *dataSize = sizeof(AudioValueRange);
                return noErr;
        }
    }
    return kCMIOHardwareUnknownPropertyError;
}

static OSStatus PlugIn_ObjectGetPropertyData(CMIOHardwarePlugInRef self, CMIOObjectID objectID, const CMIOObjectPropertyAddress* address,
                                             UInt32 qualifierDataSize, const void* qualifierData, UInt32 dataSize, UInt32* dataUsed, void* data) {
    if (!data || !dataUsed) return -50; // paramErr

    if (objectID == gPlugInObjectID) {
        if (address->mSelector == kCMIOObjectPropertyName) {
            *(CFStringRef*)data = CFSTR("DexoLink Camera Plugin");
            *dataUsed = sizeof(CFStringRef);
            return noErr;
        } else if (address->mSelector == kCMIOObjectPropertyOwnedObjects) {
            *(CMIOObjectID*)data = gDeviceObjectID;
            *dataUsed = sizeof(CMIOObjectID);
            return noErr;
        }
    } else if (objectID == gDeviceObjectID) {
        switch (address->mSelector) {
            case kCMIOObjectPropertyName:
                *(CFStringRef*)data = CFSTR("DexoLink Camera");
                *dataUsed = sizeof(CFStringRef);
                return noErr;
            case kCMIOObjectPropertyManufacturer:
                *(CFStringRef*)data = CFSTR("DexoLink");
                *dataUsed = sizeof(CFStringRef);
                return noErr;
            case kCMIODevicePropertyDeviceUID:
                *(CFStringRef*)data = CFSTR("com.dexolink.camera.virtual");
                *dataUsed = sizeof(CFStringRef);
                return noErr;
            case kCMIODevicePropertyModelUID:
                *(CFStringRef*)data = CFSTR("DexoLink Virtual Camera");
                *dataUsed = sizeof(CFStringRef);
                return noErr;
            case kCMIODevicePropertyTransportType:
                *(UInt32*)data = 'virt';
                *dataUsed = sizeof(UInt32);
                return noErr;
            case kCMIODevicePropertyDeviceIsAlive:
            case kCMIODevicePropertyDeviceIsRunning:
            case kCMIODevicePropertyDeviceCanBeDefaultDevice:
                *(UInt32*)data = 1;
                *dataUsed = sizeof(UInt32);
                return noErr;
            case kCMIODevicePropertyStreams:
            case kCMIOObjectPropertyOwnedObjects:
                *(CMIOObjectID*)data = gStreamObjectID;
                *dataUsed = sizeof(CMIOObjectID);
                return noErr;
        }
    } else if (objectID == gStreamObjectID) {
        switch (address->mSelector) {
            case kCMIOObjectPropertyName:
                *(CFStringRef*)data = CFSTR("DexoLink Video Stream");
                *dataUsed = sizeof(CFStringRef);
                return noErr;
            case kCMIOStreamPropertyDirection:
                *(UInt32*)data = 1; // 1 = Output (feeds frames to applications)
                *dataUsed = sizeof(UInt32);
                return noErr;
            case kCMIOStreamPropertyTerminalType:
                *(UInt32*)data = 0;
                *dataUsed = sizeof(UInt32);
                return noErr;
            case kCMIOStreamPropertyStartingChannel:
                *(UInt32*)data = 1;
                *dataUsed = sizeof(UInt32);
                return noErr;
            case kCMIOStreamPropertyFormatDescription:
                CFRetain(gFormatDescription);
                *(CMVideoFormatDescriptionRef*)data = gFormatDescription;
                *dataUsed = sizeof(CMVideoFormatDescriptionRef);
                return noErr;
            case kCMIOStreamPropertyFormatDescriptions: {
                CFArrayRef arr = CFArrayCreate(kCFAllocatorDefault, (const void**)&gFormatDescription, 1, &kCFTypeArrayCallBacks);
                *(CFArrayRef*)data = arr;
                *dataUsed = sizeof(CFArrayRef);
                return noErr;
            }
            case kCMIOStreamPropertyFrameRate:
                *(Float64*)data = DEXOLINK_CAM_FPS;
                *dataUsed = sizeof(Float64);
                return noErr;
            case kCMIOStreamPropertyFrameRates:
                *(Float64*)data = DEXOLINK_CAM_FPS;
                *dataUsed = sizeof(Float64);
                return noErr;
            case kCMIOStreamPropertyFrameRateRanges: {
                AudioValueRange range = { 1.0, DEXOLINK_CAM_FPS };
                *(AudioValueRange*)data = range;
                *dataUsed = sizeof(AudioValueRange);
                return noErr;
            }
        }
    }

    return kCMIOHardwareUnknownPropertyError;
}

static OSStatus PlugIn_ObjectSetPropertyData(CMIOHardwarePlugInRef self, CMIOObjectID objectID, const CMIOObjectPropertyAddress* address,
                                             UInt32 qualifierDataSize, const void* qualifierData, UInt32 dataSize, const void* data) {
    return noErr;
}

static OSStatus PlugIn_DeviceSuspend(CMIOHardwarePlugInRef self, CMIODeviceID device) { return noErr; }
static OSStatus PlugIn_DeviceResume(CMIOHardwarePlugInRef self, CMIODeviceID device) { return noErr; }

static OSStatus PlugIn_DeviceStartStream(CMIOHardwarePlugInRef self, CMIODeviceID device, CMIOStreamID stream) {
    if (gStreamTimer) return noErr;

    if (!gStreamQueue) {
        gStreamQueue = dispatch_queue_create("com.dexolink.camera.stream", DISPATCH_QUEUE_SERIAL);
    }

    gStreamTimer = dispatch_source_create(DISPATCH_SOURCE_TYPE_TIMER, 0, 0, gStreamQueue);
    uint64_t intervalNs = (uint64_t)(1000000000.0 / DEXOLINK_CAM_FPS);
    dispatch_source_set_timer(gStreamTimer, dispatch_time(DISPATCH_TIME_NOW, 0), intervalNs, 1000000); // 1ms leeway
    dispatch_source_set_event_handler(gStreamTimer, ^{
        StreamTimerTick();
    });
    dispatch_resume(gStreamTimer);

    return noErr;
}

static OSStatus PlugIn_DeviceStopStream(CMIOHardwarePlugInRef self, CMIODeviceID device, CMIOStreamID stream) {
    if (gStreamTimer) {
        dispatch_source_cancel(gStreamTimer);
        gStreamTimer = NULL;
    }
    return noErr;
}

static OSStatus PlugIn_DeviceProcessAVCCommand(CMIOHardwarePlugInRef self, CMIODeviceID device, CMIODeviceAVCCommand* ioAVCCommand) { return kCMIOHardwareIllegalOperationError; }
static OSStatus PlugIn_DeviceProcessRS422Command(CMIOHardwarePlugInRef self, CMIODeviceID device, CMIODeviceRS422Command* ioRS422Command) { return kCMIOHardwareIllegalOperationError; }

static OSStatus PlugIn_StreamCopyBufferQueue(CMIOHardwarePlugInRef self, CMIOStreamID stream,
                                             CMIODeviceStreamQueueAlteredProc queueAlteredProc, void* queueAlteredRefCon, CMSimpleQueueRef* queue) {
    if (!queue) return -50; // paramErr

    if (!gBufferQueue) {
        CMSimpleQueueCreate(kCFAllocatorDefault, 30, &gBufferQueue);
    }

    gQueueAlteredProc = queueAlteredProc;
    gQueueAlteredRefCon = queueAlteredRefCon;

    CFRetain(gBufferQueue);
    *queue = gBufferQueue;

    return noErr;
}

static OSStatus PlugIn_StreamDeckPlay(CMIOHardwarePlugInRef self, CMIOStreamID stream) { return noErr; }
static OSStatus PlugIn_StreamDeckStop(CMIOHardwarePlugInRef self, CMIOStreamID stream) { return noErr; }
static OSStatus PlugIn_StreamDeckJog(CMIOHardwarePlugInRef self, CMIOStreamID stream, SInt32 speed) { return noErr; }
static OSStatus PlugIn_StreamDeckCueTo(CMIOHardwarePlugInRef self, CMIOStreamID stream, Float64 requestedTimeframe, Boolean playOnCue) { return noErr; }

static CMIOHardwarePlugInInterface gPlugInInterface = {
    ._reserved = NULL,
    .QueryInterface = PlugIn_QueryInterface,
    .AddRef = PlugIn_AddRef,
    .Release = PlugIn_Release,
    .Initialize = PlugIn_Initialize,
    .InitializeWithObjectID = PlugIn_InitializeWithObjectID,
    .Teardown = PlugIn_Teardown,
    .ObjectShow = PlugIn_ObjectShow,
    .ObjectHasProperty = PlugIn_ObjectHasProperty,
    .ObjectIsPropertySettable = PlugIn_ObjectIsPropertySettable,
    .ObjectGetPropertyDataSize = PlugIn_ObjectGetPropertyDataSize,
    .ObjectGetPropertyData = PlugIn_ObjectGetPropertyData,
    .ObjectSetPropertyData = PlugIn_ObjectSetPropertyData,
    .DeviceSuspend = PlugIn_DeviceSuspend,
    .DeviceResume = PlugIn_DeviceResume,
    .DeviceStartStream = PlugIn_DeviceStartStream,
    .DeviceStopStream = PlugIn_DeviceStopStream,
    .DeviceProcessAVCCommand = PlugIn_DeviceProcessAVCCommand,
    .DeviceProcessRS422Command = PlugIn_DeviceProcessRS422Command,
    .StreamCopyBufferQueue = PlugIn_StreamCopyBufferQueue,
    .StreamDeckPlay = PlugIn_StreamDeckPlay,
    .StreamDeckStop = PlugIn_StreamDeckStop,
    .StreamDeckJog = PlugIn_StreamDeckJog,
    .StreamDeckCueTo = PlugIn_StreamDeckCueTo
};

static CMIOHardwarePlugInInterface* gPlugInInterfacePtr = &gPlugInInterface;

// MARK: - CFPlugIn Factory Export
void* DexoLinkCameraPluginFactory(CFAllocatorRef allocator, CFUUIDRef typeID) {
    if (CFEqual(typeID, kCMIOHardwarePlugInTypeID)) {
        return &gPlugInInterfacePtr;
    }
    return NULL;
}
