import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ByteRange_JsonCodec, ByteRange_UEBACodec } from './ByteRange.js';
export class FileProgress {
    _path;
    _size;
    _receivedBytes;
    _receivedRanges;
    constructor(path, size, receivedBytes, receivedRanges) {
        this._path = path;
        this._size = size;
        this._receivedBytes = receivedBytes;
        this._receivedRanges = receivedRanges;
    }
    get path() {
        return this._path;
    }
    get size() {
        return this._size;
    }
    get receivedBytes() {
        return this._receivedBytes;
    }
    get receivedRanges() {
        return this._receivedRanges;
    }
    toJSON() {
        return {
            path: this._path,
            size: this._size,
            receivedBytes: this._receivedBytes,
            receivedRanges: this._receivedRanges
        };
    }
    with(overrides) {
        return new FileProgress('path' in overrides ? overrides.path : this._path, 'size' in overrides ? overrides.size : this._size, 'receivedBytes' in overrides ? overrides.receivedBytes : this._receivedBytes, 'receivedRanges' in overrides ? overrides.receivedRanges : this._receivedRanges);
    }
    static fromPlain(obj) {
        return new FileProgress(obj.path, obj.size, obj.receivedBytes, obj.receivedRanges);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return FileProgress.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return FileProgress.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#FileProgress';
    baboonTypeIdentifier() {
        return FileProgress.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return FileProgress.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return FileProgress.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return FileProgress.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return FileProgress_JsonCodec.instance;
    }
    static binCodec() {
        return FileProgress_UEBACodec.instance;
    }
}
export class FileProgress_JsonCodec {
    encode(ctx, value) {
        if (this !== FileProgress_JsonCodec.lazyInstance.value) {
            return FileProgress_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "path": value.path,
            "size": value.size.toString(),
            "receivedBytes": value.receivedBytes.toString(),
            "receivedRanges": Array.from(value.receivedRanges).map(item => ByteRange_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        };
    }
    decode(ctx, json) {
        if (this !== FileProgress_JsonCodec.lazyInstance.value) {
            return FileProgress_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new FileProgress(obj["path"], BaboonJsonDecode.i64(obj["size"]), BaboonJsonDecode.i64(obj["receivedBytes"]), obj["receivedRanges"].map(item => ByteRange_JsonCodec.instance.decode(BaboonCodecContext.Default, item)));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return FileProgress_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return FileProgress_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#FileProgress';
    baboonTypeIdentifier() {
        return FileProgress_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new FileProgress_JsonCodec());
    static get instance() {
        return FileProgress_JsonCodec.lazyInstance.value;
    }
}
export class FileProgress_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== FileProgress_UEBACodec.lazyInstance.value) {
            FileProgress_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.path);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                BinTools.writeI64(buffer, value.size);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI64(buffer, value.receivedBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.receivedRanges).length);
                for (const item of value.receivedRanges) {
                    ByteRange_UEBACodec.instance.encode(ctx, item, buffer);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.path);
            BinTools.writeI64(writer, value.size);
            BinTools.writeI64(writer, value.receivedBytes);
            BinTools.writeI32(writer, Array.from(value.receivedRanges).length);
            for (const item of value.receivedRanges) {
                ByteRange_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== FileProgress_UEBACodec.lazyInstance.value) {
            return FileProgress_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const path = BinTools.readString(reader);
        const size = BinTools.readI64(reader);
        const receivedBytes = BinTools.readI64(reader);
        const receivedRanges = Array.from({ length: BinTools.readCount(reader) }, () => ByteRange_UEBACodec.instance.decode(ctx, reader));
        return new FileProgress(path, size, receivedBytes, receivedRanges);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return FileProgress_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return FileProgress_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#FileProgress';
    baboonTypeIdentifier() {
        return FileProgress_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new FileProgress_UEBACodec());
    static get instance() {
        return FileProgress_UEBACodec.lazyInstance.value;
    }
}
