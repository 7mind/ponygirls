import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RevisionInfo, RevisionInfo_JsonCodec, RevisionInfo_UEBACodec} from './RevisionInfo.js'

export class HistoryResult implements BaboonGeneratedLatest {
    private readonly _revisions: Array<RevisionInfo>;

    constructor(revisions: Array<RevisionInfo>) {
        this._revisions = revisions
    }

    public get revisions(): Array<RevisionInfo> {
        return this._revisions;
    }

    public toJSON(): Record<string, unknown> {
        return {
            revisions: this._revisions
        };
    }

    public with(overrides: {revisions?: Array<RevisionInfo>}): HistoryResult {
        return new HistoryResult(
            'revisions' in overrides ? overrides.revisions! : this._revisions
        );
    }

    public static fromPlain(obj: {revisions: Array<RevisionInfo>}): HistoryResult {
        return new HistoryResult(
            obj.revisions
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return HistoryResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return HistoryResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#HistoryResult'
    public baboonTypeIdentifier() {
        return HistoryResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return HistoryResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return HistoryResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return HistoryResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): HistoryResult_JsonCodec {
        return HistoryResult_JsonCodec.instance
    }
    public static binCodec(): HistoryResult_UEBACodec {
        return HistoryResult_UEBACodec.instance
    }
}

export class HistoryResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: HistoryResult): unknown {
        if (this !== HistoryResult_JsonCodec.lazyInstance.value) {
          return HistoryResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "revisions": Array.from(value.revisions).map(item => RevisionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): HistoryResult {
        if (this !== HistoryResult_JsonCodec .lazyInstance.value) {
            return HistoryResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new HistoryResult (
            (obj["revisions"] as unknown[]).map(item => RevisionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return HistoryResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return HistoryResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#HistoryResult'
    public baboonTypeIdentifier() {
        return HistoryResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new HistoryResult_JsonCodec())
    public static get instance(): HistoryResult_JsonCodec {
        return HistoryResult_JsonCodec.lazyInstance.value
    }
}

export class HistoryResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: HistoryResult, writer: BaboonBinWriter): void {
        if (this !== HistoryResult_UEBACodec.lazyInstance.value) {
            HistoryResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.revisions).length);
            for (const item of value.revisions) {
                RevisionInfo_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.revisions).length);
            for (const item of value.revisions) {
                RevisionInfo_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): HistoryResult {
        if (this !== HistoryResult_UEBACodec .lazyInstance.value) {
            return HistoryResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const revisions = Array.from({ length: BinTools.readCount(reader) }, () => RevisionInfo_UEBACodec.instance.decode(ctx, reader));
        return new HistoryResult(
            revisions,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return HistoryResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return HistoryResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#HistoryResult'
    public baboonTypeIdentifier() {
        return HistoryResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new HistoryResult_UEBACodec())
    public static get instance(): HistoryResult_UEBACodec {
        return HistoryResult_UEBACodec.lazyInstance.value
    }
}