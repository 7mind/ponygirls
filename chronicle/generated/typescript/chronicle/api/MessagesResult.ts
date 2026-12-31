import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ContentView, ContentView_JsonCodec, ContentView_UEBACodec} from './ContentView.js'
import {Message, Message_JsonCodec, Message_UEBACodec} from './Message.js'

export class MessagesResult implements BaboonGeneratedLatest {
    private readonly _messages: Array<Message>;
    private readonly _total: number;
    private readonly _offset: number;
    private readonly _view: ContentView;

    constructor(messages: Array<Message>, total: number, offset: number, view: ContentView) {
        this._messages = messages
        this._total = total
        this._offset = offset
        this._view = view
    }

    public get messages(): Array<Message> {
        return this._messages;
    }
    public get total(): number {
        return this._total;
    }
    public get offset(): number {
        return this._offset;
    }
    public get view(): ContentView {
        return this._view;
    }

    public toJSON(): Record<string, unknown> {
        return {
            messages: this._messages,
            total: this._total,
            offset: this._offset,
            view: this._view
        };
    }

    public with(overrides: {messages?: Array<Message>; total?: number; offset?: number; view?: ContentView}): MessagesResult {
        return new MessagesResult(
            'messages' in overrides ? overrides.messages! : this._messages,
            'total' in overrides ? overrides.total! : this._total,
            'offset' in overrides ? overrides.offset! : this._offset,
            'view' in overrides ? overrides.view! : this._view
        );
    }

    public static fromPlain(obj: {messages: Array<Message>; total: number; offset: number; view: ContentView}): MessagesResult {
        return new MessagesResult(
            obj.messages,
            obj.total,
            obj.offset,
            obj.view
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessagesResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessagesResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessagesResult'
    public baboonTypeIdentifier() {
        return MessagesResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return MessagesResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return MessagesResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return MessagesResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): MessagesResult_JsonCodec {
        return MessagesResult_JsonCodec.instance
    }
    public static binCodec(): MessagesResult_UEBACodec {
        return MessagesResult_UEBACodec.instance
    }
}

export class MessagesResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MessagesResult): unknown {
        if (this !== MessagesResult_JsonCodec.lazyInstance.value) {
          return MessagesResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "messages": Array.from(value.messages).map(item => Message_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "total": value.total,
            "offset": value.offset,
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MessagesResult {
        if (this !== MessagesResult_JsonCodec .lazyInstance.value) {
            return MessagesResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MessagesResult (
            (obj["messages"] as unknown[]).map(item => Message_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i32(obj["total"]),
            BaboonJsonDecode.i32(obj["offset"]),
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessagesResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessagesResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessagesResult'
    public baboonTypeIdentifier() {
        return MessagesResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MessagesResult_JsonCodec())
    public static get instance(): MessagesResult_JsonCodec {
        return MessagesResult_JsonCodec.lazyInstance.value
    }
}

export class MessagesResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: MessagesResult, writer: BaboonBinWriter): void {
        if (this !== MessagesResult_UEBACodec.lazyInstance.value) {
            MessagesResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI32(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.messages).length);
            for (const item of value.messages) {
                Message_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, value.total);
            BinTools.writeI32(writer, value.offset);
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): MessagesResult {
        if (this !== MessagesResult_UEBACodec .lazyInstance.value) {
            return MessagesResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const messages = Array.from({ length: BinTools.readCount(reader) }, () => Message_UEBACodec.instance.decode(ctx, reader));
        const total = BinTools.readI32(reader);
        const offset = BinTools.readI32(reader);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        return new MessagesResult(
            messages,
            total,
            offset,
            view,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessagesResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessagesResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessagesResult'
    public baboonTypeIdentifier() {
        return MessagesResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MessagesResult_UEBACodec())
    public static get instance(): MessagesResult_UEBACodec {
        return MessagesResult_UEBACodec.lazyInstance.value
    }
}