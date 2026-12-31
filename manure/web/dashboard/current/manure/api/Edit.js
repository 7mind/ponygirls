import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ValueChange_JsonCodec, ValueChange_UEBACodec } from './ValueChange.js';
export class Edit {
    _revision;
    _createdAt;
    _author;
    _change;
    constructor(revision, createdAt, author, change) {
        this._revision = revision;
        this._createdAt = createdAt;
        this._author = author;
        this._change = change;
    }
    get revision() {
        return this._revision;
    }
    get createdAt() {
        return this._createdAt;
    }
    get author() {
        return this._author;
    }
    get change() {
        return this._change;
    }
    toJSON() {
        return {
            revision: this._revision,
            createdAt: this._createdAt,
            author: this._author !== undefined ? this._author : undefined,
            change: this._change
        };
    }
    with(overrides) {
        return new Edit('revision' in overrides ? overrides.revision : this._revision, 'createdAt' in overrides ? overrides.createdAt : this._createdAt, 'author' in overrides ? overrides.author : this._author, 'change' in overrides ? overrides.change : this._change);
    }
    static fromPlain(obj) {
        return new Edit(obj.revision, obj.createdAt, obj.author, obj.change);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Edit.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Edit.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Edit';
    baboonTypeIdentifier() {
        return Edit.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Edit.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Edit.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Edit.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return Edit_JsonCodec.instance;
    }
    static binCodec() {
        return Edit_UEBACodec.instance;
    }
}
export class Edit_JsonCodec {
    encode(ctx, value) {
        if (this !== Edit_JsonCodec.lazyInstance.value) {
            return Edit_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "revision": value.revision.toString(),
            "createdAt": value.createdAt,
            "author": value.author === undefined ? null : value.author,
            "change": ValueChange_JsonCodec.instance.encode(BaboonCodecContext.Default, value.change),
        };
    }
    decode(ctx, json) {
        if (this !== Edit_JsonCodec.lazyInstance.value) {
            return Edit_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Edit(BaboonJsonDecode.i64(obj["revision"]), obj["createdAt"], obj["author"] === undefined || obj["author"] === null ? undefined : obj["author"] === undefined || obj["author"] === null ? undefined : obj["author"], ValueChange_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["change"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Edit_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Edit_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Edit';
    baboonTypeIdentifier() {
        return Edit_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Edit_JsonCodec());
    static get instance() {
        return Edit_JsonCodec.lazyInstance.value;
    }
}
export class Edit_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Edit_UEBACodec.lazyInstance.value) {
            Edit_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                BinTools.writeI64(buffer, value.revision);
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
                BinTools.writeString(buffer, value.createdAt);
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
                if (value.author === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.author);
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
                ValueChange_UEBACodec.instance.encode(ctx, value.change, buffer);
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
            BinTools.writeI64(writer, value.revision);
            BinTools.writeString(writer, value.createdAt);
            if (value.author === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.author);
            }
            ValueChange_UEBACodec.instance.encode(ctx, value.change, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Edit_UEBACodec.lazyInstance.value) {
            return Edit_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const revision = BinTools.readI64(reader);
        const createdAt = BinTools.readString(reader);
        const author = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const change = ValueChange_UEBACodec.instance.decode(ctx, reader);
        return new Edit(revision, createdAt, author, change);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Edit_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Edit_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Edit';
    baboonTypeIdentifier() {
        return Edit_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Edit_UEBACodec());
    static get instance() {
        return Edit_UEBACodec.lazyInstance.value;
    }
}
