import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Message, Message_JsonCodec, Message_UEBACodec} from './Message.js'

export class SearchHit implements BaboonGeneratedLatest {
    private readonly _message: Message;
    private readonly _chunkStart: number;
    private readonly _chunkEnd: number;
    private readonly _score: number;

    constructor(message: Message, chunkStart: number, chunkEnd: number, score: number) {
        this._message = message
        this._chunkStart = chunkStart
        this._chunkEnd = chunkEnd
        this._score = score
    }

    public get message(): Message {
        return this._message;
    }
    public get chunkStart(): number {
        return this._chunkStart;
    }
    public get chunkEnd(): number {
        return this._chunkEnd;
    }
    public get score(): number {
        return this._score;
    }

    public toJSON(): Record<string, unknown> {
        return {
            message: this._message,
            chunkStart: this._chunkStart,
            chunkEnd: this._chunkEnd,
            score: this._score
        };
    }

    public with(overrides: {message?: Message; chunkStart?: number; chunkEnd?: number; score?: number}): SearchHit {
        return new SearchHit(
            'message' in overrides ? overrides.message! : this._message,
            'chunkStart' in overrides ? overrides.chunkStart! : this._chunkStart,
            'chunkEnd' in overrides ? overrides.chunkEnd! : this._chunkEnd,
            'score' in overrides ? overrides.score! : this._score
        );
    }

    public static fromPlain(obj: {message: Message; chunkStart: number; chunkEnd: number; score: number}): SearchHit {
        return new SearchHit(
            obj.message,
            obj.chunkStart,
            obj.chunkEnd,
            obj.score
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchHit.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchHit.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SearchHit.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SearchHit.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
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
            "message": Message_JsonCodec.instance.encode(BaboonCodecContext.Default, value.message),
            "chunkStart": value.chunkStart,
            "chunkEnd": value.chunkEnd,
            "score": value.score,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchHit {
        if (this !== SearchHit_JsonCodec .lazyInstance.value) {
            return SearchHit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchHit (
            Message_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["message"]),
            BaboonJsonDecode.i32(obj["chunkStart"]),
            BaboonJsonDecode.i32(obj["chunkEnd"]),
            obj["score"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchHit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchHit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchHit'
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
                Message_UEBACodec.instance.encode(ctx, value.message, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.chunkStart);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.chunkEnd);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
            Message_UEBACodec.instance.encode(ctx, value.message, writer);
            BinTools.writeI32(writer, value.chunkStart);
            BinTools.writeI32(writer, value.chunkEnd);
            BinTools.writeF64(writer, value.score);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchHit {
        if (this !== SearchHit_UEBACodec .lazyInstance.value) {
            return SearchHit_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const message = Message_UEBACodec.instance.decode(ctx, reader);
        const chunkStart = BinTools.readI32(reader);
        const chunkEnd = BinTools.readI32(reader);
        const score = BinTools.readF64(reader);
        return new SearchHit(
            message,
            chunkStart,
            chunkEnd,
            score,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchHit_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchHit_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchHit_UEBACodec())
    public static get instance(): SearchHit_UEBACodec {
        return SearchHit_UEBACodec.lazyInstance.value
    }
}