import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Chunk, Chunk_JsonCodec, Chunk_UEBACodec} from './Chunk.js'
import {SessionInfo, SessionInfo_JsonCodec, SessionInfo_UEBACodec} from './SessionInfo.js'

export class SearchHit implements BaboonGeneratedLatest {
    private readonly _session: SessionInfo;
    private readonly _chunks: Array<Chunk>;
    private readonly _score: number;

    constructor(session: SessionInfo, chunks: Array<Chunk>, score: number) {
        this._session = session
        this._chunks = chunks
        this._score = score
    }

    public get session(): SessionInfo {
        return this._session;
    }
    public get chunks(): Array<Chunk> {
        return this._chunks;
    }
    public get score(): number {
        return this._score;
    }

    public toJSON(): Record<string, unknown> {
        return {
            session: this._session,
            chunks: this._chunks,
            score: this._score
        };
    }

    public with(overrides: {session?: SessionInfo; chunks?: Array<Chunk>; score?: number}): SearchHit {
        return new SearchHit(
            'session' in overrides ? overrides.session! : this._session,
            'chunks' in overrides ? overrides.chunks! : this._chunks,
            'score' in overrides ? overrides.score! : this._score
        );
    }

    public static fromPlain(obj: {session: SessionInfo; chunks: Array<Chunk>; score: number}): SearchHit {
        return new SearchHit(
            obj.session,
            obj.chunks,
            obj.score
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SearchHit.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SearchHit.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return SearchHit.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return SearchHit.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return SearchHit.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchHit_JsonCodec {
        return SearchHit_JsonCodec.instance
    }
    public static binCodec(): SearchHit_UEBACodec {
        return SearchHit_UEBACodec.instance
    }
}

export class SearchHit_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchHit): unknown {
        if (this !== SearchHit_JsonCodec.lazyInstance.value) {
          return SearchHit_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "session": SessionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.session),
            "chunks": Array.from(value.chunks).map(item => Chunk_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "score": value.score,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchHit {
        if (this !== SearchHit_JsonCodec .lazyInstance.value) {
            return SearchHit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchHit (
            SessionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["session"]),
            (obj["chunks"] as unknown[]).map(item => Chunk_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["score"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SearchHit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SearchHit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchHit_JsonCodec())
    public static get instance(): SearchHit_JsonCodec {
        return SearchHit_JsonCodec.lazyInstance.value
    }
}

export class SearchHit_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchHit, writer: BaboonBinWriter): void {
        if (this !== SearchHit_UEBACodec.lazyInstance.value) {
            SearchHit_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SessionInfo_UEBACodec.instance.encode(ctx, value.session, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.chunks).length);
            for (const item of value.chunks) {
                Chunk_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.score);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SessionInfo_UEBACodec.instance.encode(ctx, value.session, writer);
            BinTools.writeI32(writer, Array.from(value.chunks).length);
            for (const item of value.chunks) {
                Chunk_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeF64(writer, value.score);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchHit {
        if (this !== SearchHit_UEBACodec .lazyInstance.value) {
            return SearchHit_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const session = SessionInfo_UEBACodec.instance.decode(ctx, reader);
        const chunks = Array.from({ length: BinTools.readCount(reader) }, () => Chunk_UEBACodec.instance.decode(ctx, reader));
        const score = BinTools.readF64(reader);
        return new SearchHit(
            session,
            chunks,
            score,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SearchHit_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SearchHit_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchHit_UEBACodec())
    public static get instance(): SearchHit_UEBACodec {
        return SearchHit_UEBACodec.lazyInstance.value
    }
}