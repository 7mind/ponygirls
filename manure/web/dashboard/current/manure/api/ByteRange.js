import { BaboonBinWriter, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export class ByteRange {
    _start;
    _endExclusive;
    constructor(start, endExclusive) {
        this._start = start;
        this._endExclusive = endExclusive;
    }
    get start() {
        return this._start;
    }
    get endExclusive() {
        return this._endExclusive;
    }
    toJSON() {
        return {
            start: this._start,
            endExclusive: this._endExclusive
        };
    }
    with(overrides) {
        return new ByteRange('start' in overrides ? overrides.start : this._start, 'endExclusive' in overrides ? overrides.endExclusive : this._endExclusive);
    }
    static fromPlain(obj) {
        return new ByteRange(obj.start, obj.endExclusive);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ByteRange.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ByteRange.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ByteRange';
    baboonTypeIdentifier() {
        return ByteRange.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ByteRange.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ByteRange.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ByteRange.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return ByteRange_JsonCodec.instance;
    }
    static binCodec() {
        return ByteRange_UEBACodec.instance;
    }
}
export class ByteRange_JsonCodec {
    encode(ctx, value) {
        if (this !== ByteRange_JsonCodec.lazyInstance.value) {
            return ByteRange_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "start": value.start.toString(),
            "endExclusive": value.endExclusive.toString(),
        };
    }
    decode(ctx, json) {
        if (this !== ByteRange_JsonCodec.lazyInstance.value) {
            return ByteRange_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ByteRange(BaboonJsonDecode.i64(obj["start"]), BaboonJsonDecode.i64(obj["endExclusive"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ByteRange_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ByteRange_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ByteRange';
    baboonTypeIdentifier() {
        return ByteRange_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ByteRange_JsonCodec());
    static get instance() {
        return ByteRange_JsonCodec.lazyInstance.value;
    }
}
export class ByteRange_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ByteRange_UEBACodec.lazyInstance.value) {
            ByteRange_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                BinTools.writeI64(buffer, value.start);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI64(buffer, value.endExclusive);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeI64(writer, value.start);
            BinTools.writeI64(writer, value.endExclusive);
        }
    }
    decode(ctx, reader) {
        if (this !== ByteRange_UEBACodec.lazyInstance.value) {
            return ByteRange_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const start = BinTools.readI64(reader);
        const endExclusive = BinTools.readI64(reader);
        return new ByteRange(start, endExclusive);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ByteRange_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ByteRange_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ByteRange';
    baboonTypeIdentifier() {
        return ByteRange_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ByteRange_UEBACodec());
    static get instance() {
        return ByteRange_UEBACodec.lazyInstance.value;
    }
}
