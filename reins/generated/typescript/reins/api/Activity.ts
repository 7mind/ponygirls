import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class Activity implements BaboonGeneratedLatest {
    private readonly _kind: string;
    private readonly _text: string;
    private readonly _at: string;

    constructor(kind: string, text: string, at: string) {
        this._kind = kind
        this._text = text
        this._at = at
    }

    public get kind(): string {
        return this._kind;
    }
    public get text(): string {
        return this._text;
    }
    public get at(): string {
        return this._at;
    }

    public toJSON(): Record<string, unknown> {
        return {
            kind: this._kind,
            text: this._text,
            at: this._at
        };
    }

    public with(overrides: {kind?: string; text?: string; at?: string}): Activity {
        return new Activity(
            'kind' in overrides ? overrides.kind! : this._kind,
            'text' in overrides ? overrides.text! : this._text,
            'at' in overrides ? overrides.at! : this._at
        );
    }

    public static fromPlain(obj: {kind: string; text: string; at: string}): Activity {
        return new Activity(
            obj.kind,
            obj.text,
            obj.at
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Activity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Activity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Activity'
    public baboonTypeIdentifier() {
        return Activity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Activity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Activity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Activity.BaboonMinReaderVersions
    }
    public static jsonCodec(): Activity_JsonCodec {
        return Activity_JsonCodec.instance
    }
    public static binCodec(): Activity_UEBACodec {
        return Activity_UEBACodec.instance
    }
}

export class Activity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Activity): unknown {
        if (this !== Activity_JsonCodec.lazyInstance.value) {
          return Activity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "kind": value.kind,
            "text": value.text,
            "at": value.at,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Activity {
        if (this !== Activity_JsonCodec .lazyInstance.value) {
            return Activity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Activity (
            obj["kind"] as string,
            obj["text"] as string,
            obj["at"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Activity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Activity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Activity'
    public baboonTypeIdentifier() {
        return Activity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Activity_JsonCodec())
    public static get instance(): Activity_JsonCodec {
        return Activity_JsonCodec.lazyInstance.value
    }
}

export class Activity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Activity, writer: BaboonBinWriter): void {
        if (this !== Activity_UEBACodec.lazyInstance.value) {
            Activity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.kind);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.at);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.kind);
            BinTools.writeString(writer, value.text);
            BinTools.writeString(writer, value.at);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Activity {
        if (this !== Activity_UEBACodec .lazyInstance.value) {
            return Activity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const kind = BinTools.readString(reader);
        const text = BinTools.readString(reader);
        const at = BinTools.readString(reader);
        return new Activity(
            kind,
            text,
            at,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Activity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Activity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Activity'
    public baboonTypeIdentifier() {
        return Activity_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Activity_UEBACodec())
    public static get instance(): Activity_UEBACodec {
        return Activity_UEBACodec.lazyInstance.value
    }
}