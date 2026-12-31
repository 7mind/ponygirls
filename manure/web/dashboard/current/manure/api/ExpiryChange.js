import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export const ExpiryChange = {
    BaboonDomainVersion: '1.0.0',
    BaboonDomainIdentifier: 'manure.api',
    BaboonTypeIdentifier: 'manure.api/:#ExpiryChange',
    BaboonSameInVersions: ["1.0.0"],
    BaboonForwardReadable: { "1.0.0": "identical" },
    BaboonMinReaderVersions: { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" },
    BaboonAdtTypeIdentifier: 'manure.api/:#ExpiryChange',
    jsonCodec() {
        return ExpiryChange_JsonCodec.instance;
    },
    binCodec() {
        return ExpiryChange_UEBACodec.instance;
    }
};
export class ExpiryChange_Keep {
    $type = 'manure.api/[manure.api/:#ExpiryChange]#Keep';
    constructor() {
    }
    toJSON() {
        return {};
    }
    with(overrides) {
        return new ExpiryChange_Keep();
    }
    static fromPlain(obj) {
        return new ExpiryChange_Keep();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_Keep.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_Keep.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#ExpiryChange]#Keep';
    baboonTypeIdentifier() {
        return ExpiryChange_Keep.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ExpiryChange_Keep.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ExpiryChange_Keep.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ExpiryChange_Keep.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_Keep.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return ExpiryChange_Keep_JsonCodec.instance;
    }
    static binCodec() {
        return ExpiryChange_Keep_UEBACodec.instance;
    }
}
export class ExpiryChange_Keep_JsonCodec {
    encode(ctx, value) {
        if (this !== ExpiryChange_Keep_JsonCodec.lazyInstance.value) {
            return ExpiryChange_Keep_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {};
    }
    decode(ctx, json) {
        if (this !== ExpiryChange_Keep_JsonCodec.lazyInstance.value) {
            return ExpiryChange_Keep_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ExpiryChange_Keep();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_Keep_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_Keep_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#ExpiryChange]#Keep';
    baboonTypeIdentifier() {
        return ExpiryChange_Keep_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_Keep_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ExpiryChange_Keep_JsonCodec());
    static get instance() {
        return ExpiryChange_Keep_JsonCodec.lazyInstance.value;
    }
}
export class ExpiryChange_Keep_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ExpiryChange_Keep_UEBACodec.lazyInstance.value) {
            ExpiryChange_Keep_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
        }
    }
    decode(ctx, reader) {
        if (this !== ExpiryChange_Keep_UEBACodec.lazyInstance.value) {
            return ExpiryChange_Keep_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        return new ExpiryChange_Keep();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_Keep_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_Keep_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#ExpiryChange]#Keep';
    baboonTypeIdentifier() {
        return ExpiryChange_Keep_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_Keep_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ExpiryChange_Keep_UEBACodec());
    static get instance() {
        return ExpiryChange_Keep_UEBACodec.lazyInstance.value;
    }
}
export class ExpiryChange_Clear {
    $type = 'manure.api/[manure.api/:#ExpiryChange]#Clear';
    constructor() {
    }
    toJSON() {
        return {};
    }
    with(overrides) {
        return new ExpiryChange_Clear();
    }
    static fromPlain(obj) {
        return new ExpiryChange_Clear();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_Clear.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_Clear.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#ExpiryChange]#Clear';
    baboonTypeIdentifier() {
        return ExpiryChange_Clear.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ExpiryChange_Clear.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ExpiryChange_Clear.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ExpiryChange_Clear.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_Clear.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return ExpiryChange_Clear_JsonCodec.instance;
    }
    static binCodec() {
        return ExpiryChange_Clear_UEBACodec.instance;
    }
}
export class ExpiryChange_Clear_JsonCodec {
    encode(ctx, value) {
        if (this !== ExpiryChange_Clear_JsonCodec.lazyInstance.value) {
            return ExpiryChange_Clear_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {};
    }
    decode(ctx, json) {
        if (this !== ExpiryChange_Clear_JsonCodec.lazyInstance.value) {
            return ExpiryChange_Clear_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ExpiryChange_Clear();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_Clear_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_Clear_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#ExpiryChange]#Clear';
    baboonTypeIdentifier() {
        return ExpiryChange_Clear_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_Clear_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ExpiryChange_Clear_JsonCodec());
    static get instance() {
        return ExpiryChange_Clear_JsonCodec.lazyInstance.value;
    }
}
export class ExpiryChange_Clear_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ExpiryChange_Clear_UEBACodec.lazyInstance.value) {
            ExpiryChange_Clear_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
        }
    }
    decode(ctx, reader) {
        if (this !== ExpiryChange_Clear_UEBACodec.lazyInstance.value) {
            return ExpiryChange_Clear_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        return new ExpiryChange_Clear();
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_Clear_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_Clear_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#ExpiryChange]#Clear';
    baboonTypeIdentifier() {
        return ExpiryChange_Clear_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_Clear_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ExpiryChange_Clear_UEBACodec());
    static get instance() {
        return ExpiryChange_Clear_UEBACodec.lazyInstance.value;
    }
}
export class ExpiryChange_Set {
    $type = 'manure.api/[manure.api/:#ExpiryChange]#Set';
    _seconds;
    constructor(seconds) {
        this._seconds = seconds;
    }
    get seconds() {
        return this._seconds;
    }
    toJSON() {
        return {
            seconds: this._seconds
        };
    }
    with(overrides) {
        return new ExpiryChange_Set('seconds' in overrides ? overrides.seconds : this._seconds);
    }
    static fromPlain(obj) {
        return new ExpiryChange_Set(obj.seconds);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_Set.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_Set.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#ExpiryChange]#Set';
    baboonTypeIdentifier() {
        return ExpiryChange_Set.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ExpiryChange_Set.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ExpiryChange_Set.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ExpiryChange_Set.BaboonMinReaderVersions;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_Set.BaboonAdtTypeIdentifier;
    }
    static jsonCodec() {
        return ExpiryChange_Set_JsonCodec.instance;
    }
    static binCodec() {
        return ExpiryChange_Set_UEBACodec.instance;
    }
}
export class ExpiryChange_Set_JsonCodec {
    encode(ctx, value) {
        if (this !== ExpiryChange_Set_JsonCodec.lazyInstance.value) {
            return ExpiryChange_Set_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "seconds": value.seconds,
        };
    }
    decode(ctx, json) {
        if (this !== ExpiryChange_Set_JsonCodec.lazyInstance.value) {
            return ExpiryChange_Set_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ExpiryChange_Set(BaboonJsonDecode.i32(obj["seconds"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_Set_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_Set_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#ExpiryChange]#Set';
    baboonTypeIdentifier() {
        return ExpiryChange_Set_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_Set_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ExpiryChange_Set_JsonCodec());
    static get instance() {
        return ExpiryChange_Set_JsonCodec.lazyInstance.value;
    }
}
export class ExpiryChange_Set_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ExpiryChange_Set_UEBACodec.lazyInstance.value) {
            ExpiryChange_Set_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                BinTools.writeI32(buffer, value.seconds);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeI32(writer, value.seconds);
        }
    }
    decode(ctx, reader) {
        if (this !== ExpiryChange_Set_UEBACodec.lazyInstance.value) {
            return ExpiryChange_Set_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const seconds = BinTools.readI32(reader);
        return new ExpiryChange_Set(seconds);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_Set_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_Set_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/[manure.api/:#ExpiryChange]#Set';
    baboonTypeIdentifier() {
        return ExpiryChange_Set_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_Set_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ExpiryChange_Set_UEBACodec());
    static get instance() {
        return ExpiryChange_Set_UEBACodec.lazyInstance.value;
    }
}
export class ExpiryChange_JsonCodec {
    encode(ctx, value) {
        if (this !== ExpiryChange_JsonCodec.lazyInstance.value) {
            return ExpiryChange_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        if (value instanceof ExpiryChange_Keep) {
            return { "Keep": ExpiryChange_Keep_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof ExpiryChange_Clear) {
            return { "Clear": ExpiryChange_Clear_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        if (value instanceof ExpiryChange_Set) {
            return { "Set": ExpiryChange_Set_JsonCodec.instance.encode(BaboonCodecContext.Default, value) };
        }
        throw new Error("Unhandled ADT branch: " + value.constructor?.name);
    }
    decode(ctx, json) {
        if (this !== ExpiryChange_JsonCodec.lazyInstance.value) {
            return ExpiryChange_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Keep": return ExpiryChange_Keep_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "Clear": return ExpiryChange_Clear_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            case "Set": return ExpiryChange_Set_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key]);
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonTypeIdentifier() {
        return ExpiryChange_JsonCodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_JsonCodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ExpiryChange_JsonCodec());
    static get instance() {
        return ExpiryChange_JsonCodec.lazyInstance.value;
    }
}
export class ExpiryChange_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ExpiryChange_UEBACodec.lazyInstance.value) {
            ExpiryChange_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (value instanceof ExpiryChange_Keep) {
            BinTools.writeByte(writer, 0);
            ExpiryChange_Keep_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof ExpiryChange_Clear) {
            BinTools.writeByte(writer, 1);
            ExpiryChange_Clear_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        if (value instanceof ExpiryChange_Set) {
            BinTools.writeByte(writer, 2);
            ExpiryChange_Set_UEBACodec.instance.encode(ctx, value, writer);
            return;
        }
        throw new Error("Unhandled ADT branch: " + value.constructor?.name);
    }
    decode(ctx, reader) {
        if (this !== ExpiryChange_UEBACodec.lazyInstance.value) {
            return ExpiryChange_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return ExpiryChange_Keep_UEBACodec.instance.decode(ctx, reader);
            case 1: return ExpiryChange_Clear_UEBACodec.instance.decode(ctx, reader);
            case 2: return ExpiryChange_Set_UEBACodec.instance.decode(ctx, reader);
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ExpiryChange_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ExpiryChange_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonTypeIdentifier() {
        return ExpiryChange_UEBACodec.BaboonTypeIdentifier;
    }
    static BaboonAdtTypeIdentifier = 'manure.api/:#ExpiryChange';
    baboonAdtTypeIdentifier() {
        return ExpiryChange_UEBACodec.BaboonAdtTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ExpiryChange_UEBACodec());
    static get instance() {
        return ExpiryChange_UEBACodec.lazyInstance.value;
    }
}
