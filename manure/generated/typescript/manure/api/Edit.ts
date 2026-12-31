import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ValueChange, ValueChange_JsonCodec, ValueChange_UEBACodec} from './ValueChange.js'

export class Edit implements BaboonGeneratedLatest {
    private readonly _revision: bigint;
    private readonly _createdAt: string;
    private readonly _author: string | undefined;
    private readonly _change: ValueChange;

    constructor(revision: bigint, createdAt: string, author: string | undefined, change: ValueChange) {
        this._revision = revision
        this._createdAt = createdAt
        this._author = author
        this._change = change
    }

    public get revision(): bigint {
        return this._revision;
    }
    public get createdAt(): string {
        return this._createdAt;
    }
    public get author(): string | undefined {
        return this._author;
    }
    public get change(): ValueChange {
        return this._change;
    }

    public toJSON(): Record<string, unknown> {
        return {
            revision: this._revision,
            createdAt: this._createdAt,
            author: this._author !== undefined ? this._author : undefined,
            change: this._change
        };
    }

    public with(overrides: {revision?: bigint; createdAt?: string; author?: string | undefined; change?: ValueChange}): Edit {
        return new Edit(
            'revision' in overrides ? overrides.revision! : this._revision,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt,
            'author' in overrides ? overrides.author! : this._author,
            'change' in overrides ? overrides.change! : this._change
        );
    }

    public static fromPlain(obj: {revision: bigint; createdAt: string; author: string | undefined; change: ValueChange}): Edit {
        return new Edit(
            obj.revision,
            obj.createdAt,
            obj.author,
            obj.change
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Edit.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Edit.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Edit'
    public baboonTypeIdentifier() {
        return Edit.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Edit.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Edit.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Edit.BaboonMinReaderVersions
    }
    public static jsonCodec(): Edit_JsonCodec {
        return Edit_JsonCodec.instance
    }
    public static binCodec(): Edit_UEBACodec {
        return Edit_UEBACodec.instance
    }
}

export class Edit_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Edit): unknown {
        if (this !== Edit_JsonCodec.lazyInstance.value) {
          return Edit_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "revision": value.revision.toString(),
            "createdAt": value.createdAt,
            "author": value.author === undefined ? null : value.author,
            "change": ValueChange_JsonCodec.instance.encode(BaboonCodecContext.Default, value.change),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Edit {
        if (this !== Edit_JsonCodec .lazyInstance.value) {
            return Edit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Edit (
            BaboonJsonDecode.i64(obj["revision"]),
            obj["createdAt"] as string,
            obj["author"] === undefined || obj["author"] === null ? undefined : obj["author"] === undefined || obj["author"] === null ? undefined : obj["author"] as string,
            ValueChange_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["change"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Edit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Edit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Edit'
    public baboonTypeIdentifier() {
        return Edit_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Edit_JsonCodec())
    public static get instance(): Edit_JsonCodec {
        return Edit_JsonCodec.lazyInstance.value
    }
}

export class Edit_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Edit, writer: BaboonBinWriter): void {
        if (this !== Edit_UEBACodec.lazyInstance.value) {
            Edit_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.createdAt);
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
                if (value.author === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.author);
            }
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
                ValueChange_UEBACodec.instance.encode(ctx, value.change, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.revision);
            BinTools.writeString(writer, value.createdAt);
            if (value.author === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.author);
            }
            ValueChange_UEBACodec.instance.encode(ctx, value.change, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Edit {
        if (this !== Edit_UEBACodec .lazyInstance.value) {
            return Edit_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const revision = BinTools.readI64(reader);
        const createdAt = BinTools.readString(reader);
        const author = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const change = ValueChange_UEBACodec.instance.decode(ctx, reader);
        return new Edit(
            revision,
            createdAt,
            author,
            change,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Edit_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Edit_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Edit'
    public baboonTypeIdentifier() {
        return Edit_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Edit_UEBACodec())
    public static get instance(): Edit_UEBACodec {
        return Edit_UEBACodec.lazyInstance.value
    }
}