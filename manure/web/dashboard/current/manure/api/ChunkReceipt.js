import { BaboonBinWriter, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export class ChunkReceipt {
    _path;
    _offset;
    _length;
    _receivedBytes;
    constructor(path, offset, length, receivedBytes) {
        this._path = path;
        this._offset = offset;
        this._length = length;
        this._receivedBytes = receivedBytes;
    }
    get path() {
        return this._path;
    }
    get offset() {
        return this._offset;
    }
    get length() {
        return this._length;
    }
    get receivedBytes() {
        return this._receivedBytes;
    }
    toJSON() {
        return {
            path: this._path,
            offset: this._offset,
            length: this._length,
            receivedBytes: this._receivedBytes
        };
    }
    with(overrides) {
        return new ChunkReceipt('path' in overrides ? overrides.path : this._path, 'offset' in overrides ? overrides.offset : this._offset, 'length' in overrides ? overrides.length : this._length, 'receivedBytes' in overrides ? overrides.receivedBytes : this._receivedBytes);
    }
    static fromPlain(obj) {
        return new ChunkReceipt(obj.path, obj.offset, obj.length, obj.receivedBytes);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ChunkReceipt.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ChunkReceipt.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ChunkReceipt';
    baboonTypeIdentifier() {
        return ChunkReceipt.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ChunkReceipt.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ChunkReceipt.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ChunkReceipt.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return ChunkReceipt_JsonCodec.instance;
    }
    static binCodec() {
        return ChunkReceipt_UEBACodec.instance;
    }
}
export class ChunkReceipt_JsonCodec {
    encode(ctx, value) {
        if (this !== ChunkReceipt_JsonCodec.lazyInstance.value) {
            return ChunkReceipt_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "path": value.path,
            "offset": value.offset.toString(),
            "length": value.length,
            "receivedBytes": value.receivedBytes.toString(),
        };
    }
    decode(ctx, json) {
        if (this !== ChunkReceipt_JsonCodec.lazyInstance.value) {
            return ChunkReceipt_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ChunkReceipt(obj["path"], BaboonJsonDecode.i64(obj["offset"]), BaboonJsonDecode.i32(obj["length"]), BaboonJsonDecode.i64(obj["receivedBytes"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ChunkReceipt_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ChunkReceipt_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ChunkReceipt';
    baboonTypeIdentifier() {
        return ChunkReceipt_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ChunkReceipt_JsonCodec());
    static get instance() {
        return ChunkReceipt_JsonCodec.lazyInstance.value;
    }
}
export class ChunkReceipt_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ChunkReceipt_UEBACodec.lazyInstance.value) {
            ChunkReceipt_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeI64(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI32(buffer, value.length);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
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
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.path);
            BinTools.writeI64(writer, value.offset);
            BinTools.writeI32(writer, value.length);
            BinTools.writeI64(writer, value.receivedBytes);
        }
    }
    decode(ctx, reader) {
        if (this !== ChunkReceipt_UEBACodec.lazyInstance.value) {
            return ChunkReceipt_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const path = BinTools.readString(reader);
        const offset = BinTools.readI64(reader);
        const length = BinTools.readI32(reader);
        const receivedBytes = BinTools.readI64(reader);
        return new ChunkReceipt(path, offset, length, receivedBytes);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ChunkReceipt_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ChunkReceipt_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ChunkReceipt';
    baboonTypeIdentifier() {
        return ChunkReceipt_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ChunkReceipt_UEBACodec());
    static get instance() {
        return ChunkReceipt_UEBACodec.lazyInstance.value;
    }
}
