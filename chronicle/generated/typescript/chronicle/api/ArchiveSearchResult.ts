import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ArchiveResult, ArchiveResult_JsonCodec, ArchiveResult_UEBACodec} from './ArchiveResult.js'
import {ArchiveSearchEvidence, ArchiveSearchEvidence_JsonCodec, ArchiveSearchEvidence_UEBACodec} from './ArchiveSearchEvidence.js'

export class ArchiveSearchResult implements BaboonGeneratedLatest {
    private readonly _page: ArchiveResult;
    private readonly _evidence: Array<ArchiveSearchEvidence>;

    constructor(page: ArchiveResult, evidence: Array<ArchiveSearchEvidence>) {
        this._page = page
        this._evidence = evidence
    }

    public get page(): ArchiveResult {
        return this._page;
    }
    public get evidence(): Array<ArchiveSearchEvidence> {
        return this._evidence;
    }

    public toJSON(): Record<string, unknown> {
        return {
            page: this._page,
            evidence: this._evidence
        };
    }

    public with(overrides: {page?: ArchiveResult; evidence?: Array<ArchiveSearchEvidence>}): ArchiveSearchResult {
        return new ArchiveSearchResult(
            'page' in overrides ? overrides.page! : this._page,
            'evidence' in overrides ? overrides.evidence! : this._evidence
        );
    }

    public static fromPlain(obj: {page: ArchiveResult; evidence: Array<ArchiveSearchEvidence>}): ArchiveSearchResult {
        return new ArchiveSearchResult(
            obj.page,
            obj.evidence
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSearchResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSearchResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSearchResult'
    public baboonTypeIdentifier() {
        return ArchiveSearchResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ArchiveSearchResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ArchiveSearchResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ArchiveSearchResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArchiveSearchResult_JsonCodec {
        return ArchiveSearchResult_JsonCodec.instance
    }
    public static binCodec(): ArchiveSearchResult_UEBACodec {
        return ArchiveSearchResult_UEBACodec.instance
    }
}

export class ArchiveSearchResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveSearchResult): unknown {
        if (this !== ArchiveSearchResult_JsonCodec.lazyInstance.value) {
          return ArchiveSearchResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "page": ArchiveResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.page),
            "evidence": Array.from(value.evidence).map(item => ArchiveSearchEvidence_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveSearchResult {
        if (this !== ArchiveSearchResult_JsonCodec .lazyInstance.value) {
            return ArchiveSearchResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArchiveSearchResult (
            ArchiveResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["page"]),
            (obj["evidence"] as unknown[]).map(item => ArchiveSearchEvidence_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSearchResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSearchResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSearchResult'
    public baboonTypeIdentifier() {
        return ArchiveSearchResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveSearchResult_JsonCodec())
    public static get instance(): ArchiveSearchResult_JsonCodec {
        return ArchiveSearchResult_JsonCodec.lazyInstance.value
    }
}

export class ArchiveSearchResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveSearchResult, writer: BaboonBinWriter): void {
        if (this !== ArchiveSearchResult_UEBACodec.lazyInstance.value) {
            ArchiveSearchResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ArchiveResult_UEBACodec.instance.encode(ctx, value.page, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.evidence).length);
            for (const item of value.evidence) {
                ArchiveSearchEvidence_UEBACodec.instance.encode(ctx, item, buffer);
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
            ArchiveResult_UEBACodec.instance.encode(ctx, value.page, writer);
            BinTools.writeI32(writer, Array.from(value.evidence).length);
            for (const item of value.evidence) {
                ArchiveSearchEvidence_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArchiveSearchResult {
        if (this !== ArchiveSearchResult_UEBACodec .lazyInstance.value) {
            return ArchiveSearchResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const page = ArchiveResult_UEBACodec.instance.decode(ctx, reader);
        const evidence = Array.from({ length: BinTools.readCount(reader) }, () => ArchiveSearchEvidence_UEBACodec.instance.decode(ctx, reader));
        return new ArchiveSearchResult(
            page,
            evidence,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSearchResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSearchResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSearchResult'
    public baboonTypeIdentifier() {
        return ArchiveSearchResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveSearchResult_UEBACodec())
    public static get instance(): ArchiveSearchResult_UEBACodec {
        return ArchiveSearchResult_UEBACodec.lazyInstance.value
    }
}