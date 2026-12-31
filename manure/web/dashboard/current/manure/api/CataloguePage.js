import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { Artifact_JsonCodec, Artifact_UEBACodec } from './Artifact.js';
export class CataloguePage {
    _artifacts;
    _nextCursor;
    constructor(artifacts, nextCursor) {
        this._artifacts = artifacts;
        this._nextCursor = nextCursor;
    }
    get artifacts() {
        return this._artifacts;
    }
    get nextCursor() {
        return this._nextCursor;
    }
    toJSON() {
        return {
            artifacts: this._artifacts,
            nextCursor: this._nextCursor !== undefined ? this._nextCursor : undefined
        };
    }
    with(overrides) {
        return new CataloguePage('artifacts' in overrides ? overrides.artifacts : this._artifacts, 'nextCursor' in overrides ? overrides.nextCursor : this._nextCursor);
    }
    static fromPlain(obj) {
        return new CataloguePage(obj.artifacts, obj.nextCursor);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return CataloguePage.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return CataloguePage.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#CataloguePage';
    baboonTypeIdentifier() {
        return CataloguePage.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return CataloguePage.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return CataloguePage.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return CataloguePage.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return CataloguePage_JsonCodec.instance;
    }
    static binCodec() {
        return CataloguePage_UEBACodec.instance;
    }
}
export class CataloguePage_JsonCodec {
    encode(ctx, value) {
        if (this !== CataloguePage_JsonCodec.lazyInstance.value) {
            return CataloguePage_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifacts": Array.from(value.artifacts).map(item => Artifact_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "nextCursor": value.nextCursor === undefined ? null : value.nextCursor,
        };
    }
    decode(ctx, json) {
        if (this !== CataloguePage_JsonCodec.lazyInstance.value) {
            return CataloguePage_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new CataloguePage(obj["artifacts"].map(item => Artifact_JsonCodec.instance.decode(BaboonCodecContext.Default, item)), obj["nextCursor"] === undefined || obj["nextCursor"] === null ? undefined : obj["nextCursor"] === undefined || obj["nextCursor"] === null ? undefined : obj["nextCursor"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return CataloguePage_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return CataloguePage_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#CataloguePage';
    baboonTypeIdentifier() {
        return CataloguePage_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new CataloguePage_JsonCodec());
    static get instance() {
        return CataloguePage_JsonCodec.lazyInstance.value;
    }
}
export class CataloguePage_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== CataloguePage_UEBACodec.lazyInstance.value) {
            CataloguePage_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeI32(buffer, Array.from(value.artifacts).length);
                for (const item of value.artifacts) {
                    Artifact_UEBACodec.instance.encode(ctx, item, buffer);
                }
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
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.nextCursor === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.nextCursor);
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
            BinTools.writeI32(writer, Array.from(value.artifacts).length);
            for (const item of value.artifacts) {
                Artifact_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.nextCursor === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.nextCursor);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== CataloguePage_UEBACodec.lazyInstance.value) {
            return CataloguePage_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifacts = Array.from({ length: BinTools.readCount(reader) }, () => Artifact_UEBACodec.instance.decode(ctx, reader));
        const nextCursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new CataloguePage(artifacts, nextCursor);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return CataloguePage_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return CataloguePage_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#CataloguePage';
    baboonTypeIdentifier() {
        return CataloguePage_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new CataloguePage_UEBACodec());
    static get instance() {
        return CataloguePage_UEBACodec.lazyInstance.value;
    }
}
