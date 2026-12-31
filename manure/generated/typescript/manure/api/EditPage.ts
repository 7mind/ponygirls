import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Edit, Edit_JsonCodec, Edit_UEBACodec} from './Edit.js'

export class EditPage implements BaboonGeneratedLatest {
    private readonly _edits: Array<Edit>;
    private readonly _nextBefore: bigint | undefined;

    constructor(edits: Array<Edit>, nextBefore: bigint | undefined) {
        this._edits = edits
        this._nextBefore = nextBefore
    }

    public get edits(): Array<Edit> {
        return this._edits;
    }
    public get nextBefore(): bigint | undefined {
        return this._nextBefore;
    }

    public toJSON(): Record<string, unknown> {
        return {
            edits: this._edits,
            nextBefore: this._nextBefore !== undefined ? this._nextBefore : undefined
        };
    }

    public with(overrides: {edits?: Array<Edit>; nextBefore?: bigint | undefined}): EditPage {
        return new EditPage(
            'edits' in overrides ? overrides.edits! : this._edits,
            'nextBefore' in overrides ? overrides.nextBefore! : this._nextBefore
        );
    }

    public static fromPlain(obj: {edits: Array<Edit>; nextBefore: bigint | undefined}): EditPage {
        return new EditPage(
            obj.edits,
            obj.nextBefore
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return EditPage.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return EditPage.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#EditPage'
    public baboonTypeIdentifier() {
        return EditPage.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return EditPage.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return EditPage.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return EditPage.BaboonMinReaderVersions
    }
    public static jsonCodec(): EditPage_JsonCodec {
        return EditPage_JsonCodec.instance
    }
    public static binCodec(): EditPage_UEBACodec {
        return EditPage_UEBACodec.instance
    }
}

export class EditPage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: EditPage): unknown {
        if (this !== EditPage_JsonCodec.lazyInstance.value) {
          return EditPage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "edits": Array.from(value.edits).map(item => Edit_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "nextBefore": value.nextBefore === undefined ? null : value.nextBefore.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): EditPage {
        if (this !== EditPage_JsonCodec .lazyInstance.value) {
            return EditPage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new EditPage (
            (obj["edits"] as unknown[]).map(item => Edit_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["nextBefore"] === undefined || obj["nextBefore"] === null ? undefined : obj["nextBefore"] === undefined || obj["nextBefore"] === null ? undefined : BaboonJsonDecode.i64(obj["nextBefore"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return EditPage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return EditPage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#EditPage'
    public baboonTypeIdentifier() {
        return EditPage_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EditPage_JsonCodec())
    public static get instance(): EditPage_JsonCodec {
        return EditPage_JsonCodec.lazyInstance.value
    }
}

export class EditPage_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: EditPage, writer: BaboonBinWriter): void {
        if (this !== EditPage_UEBACodec.lazyInstance.value) {
            EditPage_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.edits).length);
            for (const item of value.edits) {
                Edit_UEBACodec.instance.encode(ctx, item, buffer);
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
                if (value.nextBefore === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.nextBefore);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.edits).length);
            for (const item of value.edits) {
                Edit_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.nextBefore === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.nextBefore);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): EditPage {
        if (this !== EditPage_UEBACodec .lazyInstance.value) {
            return EditPage_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const edits = Array.from({ length: BinTools.readCount(reader) }, () => Edit_UEBACodec.instance.decode(ctx, reader));
        const nextBefore = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        return new EditPage(
            edits,
            nextBefore,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return EditPage_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return EditPage_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#EditPage'
    public baboonTypeIdentifier() {
        return EditPage_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EditPage_UEBACodec())
    public static get instance(): EditPage_UEBACodec {
        return EditPage_UEBACodec.lazyInstance.value
    }
}