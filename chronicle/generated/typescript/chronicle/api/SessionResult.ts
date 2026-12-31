import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Chunk, Chunk_JsonCodec, Chunk_UEBACodec} from './Chunk.js'
import {SessionInfo, SessionInfo_JsonCodec, SessionInfo_UEBACodec} from './SessionInfo.js'

export class SessionResult implements BaboonGeneratedLatest {
    private readonly _session: SessionInfo;
    private readonly _chunks: Array<Chunk>;

    constructor(session: SessionInfo, chunks: Array<Chunk>) {
        this._session = session
        this._chunks = chunks
    }

    public get session(): SessionInfo {
        return this._session;
    }
    public get chunks(): Array<Chunk> {
        return this._chunks;
    }

    public toJSON(): Record<string, unknown> {
        return {
            session: this._session,
            chunks: this._chunks
        };
    }

    public with(overrides: {session?: SessionInfo; chunks?: Array<Chunk>}): SessionResult {
        return new SessionResult(
            'session' in overrides ? overrides.session! : this._session,
            'chunks' in overrides ? overrides.chunks! : this._chunks
        );
    }

    public static fromPlain(obj: {session: SessionInfo; chunks: Array<Chunk>}): SessionResult {
        return new SessionResult(
            obj.session,
            obj.chunks
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SessionResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SessionResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SessionResult'
    public baboonTypeIdentifier() {
        return SessionResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return SessionResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return SessionResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return SessionResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): SessionResult_JsonCodec {
        return SessionResult_JsonCodec.instance
    }
    public static binCodec(): SessionResult_UEBACodec {
        return SessionResult_UEBACodec.instance
    }
}

export class SessionResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SessionResult): unknown {
        if (this !== SessionResult_JsonCodec.lazyInstance.value) {
          return SessionResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "session": SessionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.session),
            "chunks": Array.from(value.chunks).map(item => Chunk_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SessionResult {
        if (this !== SessionResult_JsonCodec .lazyInstance.value) {
            return SessionResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SessionResult (
            SessionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["session"]),
            (obj["chunks"] as unknown[]).map(item => Chunk_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SessionResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SessionResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SessionResult'
    public baboonTypeIdentifier() {
        return SessionResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SessionResult_JsonCodec())
    public static get instance(): SessionResult_JsonCodec {
        return SessionResult_JsonCodec.lazyInstance.value
    }
}

export class SessionResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SessionResult, writer: BaboonBinWriter): void {
        if (this !== SessionResult_UEBACodec.lazyInstance.value) {
            SessionResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SessionInfo_UEBACodec.instance.encode(ctx, value.session, writer);
            BinTools.writeI32(writer, Array.from(value.chunks).length);
            for (const item of value.chunks) {
                Chunk_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SessionResult {
        if (this !== SessionResult_UEBACodec .lazyInstance.value) {
            return SessionResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const session = SessionInfo_UEBACodec.instance.decode(ctx, reader);
        const chunks = Array.from({ length: BinTools.readCount(reader) }, () => Chunk_UEBACodec.instance.decode(ctx, reader));
        return new SessionResult(
            session,
            chunks,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SessionResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SessionResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SessionResult'
    public baboonTypeIdentifier() {
        return SessionResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SessionResult_UEBACodec())
    public static get instance(): SessionResult_UEBACodec {
        return SessionResult_UEBACodec.lazyInstance.value
    }
}