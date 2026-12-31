import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { Edit_JsonCodec, Edit_UEBACodec } from './Edit.js';
export class EditPage {
    _edits;
    _nextBefore;
    constructor(edits, nextBefore) {
        this._edits = edits;
        this._nextBefore = nextBefore;
    }
    get edits() {
        return this._edits;
    }
    get nextBefore() {
        return this._nextBefore;
    }
    toJSON() {
        return {
            edits: this._edits,
            nextBefore: this._nextBefore !== undefined ? this._nextBefore : undefined
        };
    }
    with(overrides) {
        return new EditPage('edits' in overrides ? overrides.edits : this._edits, 'nextBefore' in overrides ? overrides.nextBefore : this._nextBefore);
    }
    static fromPlain(obj) {
        return new EditPage(obj.edits, obj.nextBefore);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return EditPage.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return EditPage.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#EditPage';
    baboonTypeIdentifier() {
        return EditPage.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return EditPage.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return EditPage.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return EditPage.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return EditPage_JsonCodec.instance;
    }
    static binCodec() {
        return EditPage_UEBACodec.instance;
    }
}
export class EditPage_JsonCodec {
    encode(ctx, value) {
        if (this !== EditPage_JsonCodec.lazyInstance.value) {
            return EditPage_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "edits": Array.from(value.edits).map(item => Edit_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "nextBefore": value.nextBefore === undefined ? null : value.nextBefore.toString(),
        };
    }
    decode(ctx, json) {
        if (this !== EditPage_JsonCodec.lazyInstance.value) {
            return EditPage_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new EditPage(obj["edits"].map(item => Edit_JsonCodec.instance.decode(BaboonCodecContext.Default, item)), obj["nextBefore"] === undefined || obj["nextBefore"] === null ? undefined : obj["nextBefore"] === undefined || obj["nextBefore"] === null ? undefined : BaboonJsonDecode.i64(obj["nextBefore"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return EditPage_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return EditPage_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#EditPage';
    baboonTypeIdentifier() {
        return EditPage_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new EditPage_JsonCodec());
    static get instance() {
        return EditPage_JsonCodec.lazyInstance.value;
    }
}
export class EditPage_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== EditPage_UEBACodec.lazyInstance.value) {
            EditPage_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeI32(buffer, Array.from(value.edits).length);
                for (const item of value.edits) {
                    Edit_UEBACodec.instance.encode(ctx, item, buffer);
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
                if (value.nextBefore === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, value.nextBefore);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length)))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeI32(writer, Array.from(value.edits).length);
            for (const item of value.edits) {
                Edit_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.nextBefore === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.nextBefore);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== EditPage_UEBACodec.lazyInstance.value) {
            return EditPage_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const edits = Array.from({ length: BinTools.readCount(reader) }, () => Edit_UEBACodec.instance.decode(ctx, reader));
        const nextBefore = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        return new EditPage(edits, nextBefore);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return EditPage_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return EditPage_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#EditPage';
    baboonTypeIdentifier() {
        return EditPage_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new EditPage_UEBACodec());
    static get instance() {
        return EditPage_UEBACodec.lazyInstance.value;
    }
}
