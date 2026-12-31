import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Message, Message_JsonCodec, Message_UEBACodec} from './Message.js'

export class HistoryResult implements BaboonGeneratedLatest {
    private readonly _messages: Array<Message>;
    private readonly _head: number;
    private readonly _next: number;

    constructor(messages: Array<Message>, head: number, next: number) {
        this._messages = messages
        this._head = head
        this._next = next
    }

    public get messages(): Array<Message> {
        return this._messages;
    }
    public get head(): number {
        return this._head;
    }
    public get next(): number {
        return this._next;
    }

    public toJSON(): Record<string, unknown> {
        return {
            messages: this._messages,
            head: this._head,
            next: this._next
        };
    }

    public with(overrides: {messages?: Array<Message>; head?: number; next?: number}): HistoryResult {
        return new HistoryResult(
            'messages' in overrides ? overrides.messages! : this._messages,
            'head' in overrides ? overrides.head! : this._head,
            'next' in overrides ? overrides.next! : this._next
        );
    }

    public static fromPlain(obj: {messages: Array<Message>; head: number; next: number}): HistoryResult {
        return new HistoryResult(
            obj.messages,
            obj.head,
            obj.next
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return HistoryResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return HistoryResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#HistoryResult'
    public baboonTypeIdentifier() {
        return HistoryResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return HistoryResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return HistoryResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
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
            "messages": Array.from(value.messages).map(item => Message_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "head": value.head,
            "next": value.next,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): HistoryResult {
        if (this !== HistoryResult_JsonCodec .lazyInstance.value) {
            return HistoryResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new HistoryResult (
            (obj["messages"] as unknown[]).map(item => Message_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i32(obj["head"]),
            BaboonJsonDecode.i32(obj["next"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return HistoryResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return HistoryResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#HistoryResult'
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
                
                BinTools.writeI32(buffer, value.head);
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
            BinTools.writeI32(writer, value.head);
            BinTools.writeI32(writer, value.next);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): HistoryResult {
        if (this !== HistoryResult_UEBACodec .lazyInstance.value) {
            return HistoryResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const messages = Array.from({ length: BinTools.readCount(reader) }, () => Message_UEBACodec.instance.decode(ctx, reader));
        const head = BinTools.readI32(reader);
        const next = BinTools.readI32(reader);
        return new HistoryResult(
            messages,
            head,
            next,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return HistoryResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return HistoryResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#HistoryResult'
    public baboonTypeIdentifier() {
        return HistoryResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new HistoryResult_UEBACodec())
    public static get instance(): HistoryResult_UEBACodec {
        return HistoryResult_UEBACodec.lazyInstance.value
    }
}