import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {SearchHit, SearchHit_JsonCodec, SearchHit_UEBACodec} from './SearchHit.js'

export class RelatedResult implements BaboonGeneratedLatest {
    private readonly _sessions: Array<SearchHit>;

    constructor(sessions: Array<SearchHit>) {
        this._sessions = sessions
    }

    public get sessions(): Array<SearchHit> {
        return this._sessions;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessions: this._sessions
        };
    }

    public with(overrides: {sessions?: Array<SearchHit>}): RelatedResult {
        return new RelatedResult(
            'sessions' in overrides ? overrides.sessions! : this._sessions
        );
    }

    public static fromPlain(obj: {sessions: Array<SearchHit>}): RelatedResult {
        return new RelatedResult(
            obj.sessions
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RelatedResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RelatedResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RelatedResult'
    public baboonTypeIdentifier() {
        return RelatedResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return RelatedResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return RelatedResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return RelatedResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RelatedResult_JsonCodec {
        return RelatedResult_JsonCodec.instance
    }
    public static binCodec(): RelatedResult_UEBACodec {
        return RelatedResult_UEBACodec.instance
    }
}

export class RelatedResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RelatedResult): unknown {
        if (this !== RelatedResult_JsonCodec.lazyInstance.value) {
          return RelatedResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessions": Array.from(value.sessions).map(item => SearchHit_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RelatedResult {
        if (this !== RelatedResult_JsonCodec .lazyInstance.value) {
            return RelatedResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RelatedResult (
            (obj["sessions"] as unknown[]).map(item => SearchHit_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RelatedResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RelatedResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RelatedResult'
    public baboonTypeIdentifier() {
        return RelatedResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelatedResult_JsonCodec())
    public static get instance(): RelatedResult_JsonCodec {
        return RelatedResult_JsonCodec.lazyInstance.value
    }
}

export class RelatedResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RelatedResult, writer: BaboonBinWriter): void {
        if (this !== RelatedResult_UEBACodec.lazyInstance.value) {
            RelatedResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.sessions).length);
            for (const item of value.sessions) {
                SearchHit_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.sessions).length);
            for (const item of value.sessions) {
                SearchHit_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RelatedResult {
        if (this !== RelatedResult_UEBACodec .lazyInstance.value) {
            return RelatedResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessions = Array.from({ length: BinTools.readCount(reader) }, () => SearchHit_UEBACodec.instance.decode(ctx, reader));
        return new RelatedResult(
            sessions,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RelatedResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RelatedResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RelatedResult'
    public baboonTypeIdentifier() {
        return RelatedResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelatedResult_UEBACodec())
    public static get instance(): RelatedResult_UEBACodec {
        return RelatedResult_UEBACodec.lazyInstance.value
    }
}