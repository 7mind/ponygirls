import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Message, Message_JsonCodec, Message_UEBACodec} from './Message.js'

export class PullResult implements BaboonGeneratedLatest {
    private readonly _messages: Array<Message>;
    private readonly _omitted: number;
    private readonly _next: number;

    constructor(messages: Array<Message>, omitted: number, next: number) {
        this._messages = messages
        this._omitted = omitted
        this._next = next
    }

    public get messages(): Array<Message> {
        return this._messages;
    }
    public get omitted(): number {
        return this._omitted;
    }
    public get next(): number {
        return this._next;
    }

    public toJSON(): Record<string, unknown> {
        return {
            messages: this._messages,
            omitted: this._omitted,
            next: this._next
        };
    }

    public with(overrides: {messages?: Array<Message>; omitted?: number; next?: number}): PullResult {
        return new PullResult(
            'messages' in overrides ? overrides.messages! : this._messages,
            'omitted' in overrides ? overrides.omitted! : this._omitted,
            'next' in overrides ? overrides.next! : this._next
        );
    }

    public static fromPlain(obj: {messages: Array<Message>; omitted: number; next: number}): PullResult {
        return new PullResult(
            obj.messages,
            obj.omitted,
            obj.next
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PullResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PullResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PullResult'
    public baboonTypeIdentifier() {
        return PullResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return PullResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return PullResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return PullResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): PullResult_JsonCodec {
        return PullResult_JsonCodec.instance
    }
    public static binCodec(): PullResult_UEBACodec {
        return PullResult_UEBACodec.instance
    }
}

export class PullResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PullResult): unknown {
        if (this !== PullResult_JsonCodec.lazyInstance.value) {
          return PullResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "messages": Array.from(value.messages).map(item => Message_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "omitted": value.omitted,
            "next": value.next,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PullResult {
        if (this !== PullResult_JsonCodec .lazyInstance.value) {
            return PullResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PullResult (
            (obj["messages"] as unknown[]).map(item => Message_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i32(obj["omitted"]),
            BaboonJsonDecode.i32(obj["next"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PullResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PullResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PullResult'
    public baboonTypeIdentifier() {
        return PullResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PullResult_JsonCodec())
    public static get instance(): PullResult_JsonCodec {
        return PullResult_JsonCodec.lazyInstance.value
    }
}

export class PullResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PullResult, writer: BaboonBinWriter): void {
        if (this !== PullResult_UEBACodec.lazyInstance.value) {
            PullResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.messages).length);
            for (const item of value.messages) {
                Message_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.omitted);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.next);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.messages).length);
            for (const item of value.messages) {
                Message_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, value.omitted);
            BinTools.writeI32(writer, value.next);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PullResult {
        if (this !== PullResult_UEBACodec .lazyInstance.value) {
            return PullResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const messages = Array.from({ length: BinTools.readCount(reader) }, () => Message_UEBACodec.instance.decode(ctx, reader));
        const omitted = BinTools.readI32(reader);
        const next = BinTools.readI32(reader);
        return new PullResult(
            messages,
            omitted,
            next,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PullResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PullResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PullResult'
    public baboonTypeIdentifier() {
        return PullResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PullResult_UEBACodec())
    public static get instance(): PullResult_UEBACodec {
        return PullResult_UEBACodec.lazyInstance.value
    }
}