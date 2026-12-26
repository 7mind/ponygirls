import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'

export type Content = Content_Question | Content_OperatorAction | Content_Answer

export const Content = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'reins.api',
    BaboonTypeIdentifier: 'reins.api/:#Content',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'reins.api/:#Content',
    jsonCodec(): Content_JsonCodec {
        return Content_JsonCodec.instance
    }
} as const

export class Content_Question implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Content]#Question' as const;
    private readonly _options: Array<string>;
    private readonly _recommended: Array<number>;
    private readonly _recommendation: string;
    private readonly _answer: string | undefined;

    constructor(options: Array<string>, recommended: Array<number>, recommendation: string, answer: string | undefined) {
        this._options = options
        this._recommended = recommended
        this._recommendation = recommendation
        this._answer = answer
    }

    public get options(): Array<string> {
        return this._options;
    }
    public get recommended(): Array<number> {
        return this._recommended;
    }
    public get recommendation(): string {
        return this._recommendation;
    }
    public get answer(): string | undefined {
        return this._answer;
    }

    public toJSON(): Record<string, unknown> {
        return {
            options: this._options,
            recommended: this._recommended,
            recommendation: this._recommendation,
            answer: this._answer !== undefined ? this._answer : undefined
        };
    }

    public with(overrides: {options?: Array<string>; recommended?: Array<number>; recommendation?: string; answer?: string | undefined}): Content_Question {
        return new Content_Question(
            'options' in overrides ? overrides.options! : this._options,
            'recommended' in overrides ? overrides.recommended! : this._recommended,
            'recommendation' in overrides ? overrides.recommendation! : this._recommendation,
            'answer' in overrides ? overrides.answer! : this._answer
        );
    }

    public static fromPlain(obj: {options: Array<string>; recommended: Array<number>; recommendation: string; answer: string | undefined}): Content_Question {
        return new Content_Question(
            obj.options,
            obj.recommended,
            obj.recommendation,
            obj.answer
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Question.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Content_Question.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Content]#Question'
    public baboonTypeIdentifier() {
        return Content_Question.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Question.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Question.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Question.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Question.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Question_JsonCodec {
        return Content_Question_JsonCodec.instance
    }
}

export class Content_Question_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Question): unknown {
        if (this !== Content_Question_JsonCodec.lazyInstance.value) {
          return Content_Question_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "options": Array.from(value.options),
            "recommended": Array.from(value.recommended),
            "recommendation": value.recommendation,
            "answer": value.answer === undefined ? null : value.answer,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Question {
        if (this !== Content_Question_JsonCodec .lazyInstance.value) {
            return Content_Question_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Question (
            (obj["options"] as unknown[]).map(item => item as string),
            (obj["recommended"] as unknown[]).map(item => BaboonJsonDecode.i32(item)),
            obj["recommendation"] as string,
            obj["answer"] === undefined || obj["answer"] === null ? undefined : obj["answer"] === undefined || obj["answer"] === null ? undefined : obj["answer"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Question_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Content_Question_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Content]#Question'
    public baboonTypeIdentifier() {
        return Content_Question_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Question_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Question_JsonCodec())
    public static get instance(): Content_Question_JsonCodec {
        return Content_Question_JsonCodec.lazyInstance.value
    }
}

export class Content_OperatorAction implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Content]#OperatorAction' as const;
    private readonly _instructions: string;
    private readonly _note: string | undefined;

    constructor(instructions: string, note: string | undefined) {
        this._instructions = instructions
        this._note = note
    }

    public get instructions(): string {
        return this._instructions;
    }
    public get note(): string | undefined {
        return this._note;
    }

    public toJSON(): Record<string, unknown> {
        return {
            instructions: this._instructions,
            note: this._note !== undefined ? this._note : undefined
        };
    }

    public with(overrides: {instructions?: string; note?: string | undefined}): Content_OperatorAction {
        return new Content_OperatorAction(
            'instructions' in overrides ? overrides.instructions! : this._instructions,
            'note' in overrides ? overrides.note! : this._note
        );
    }

    public static fromPlain(obj: {instructions: string; note: string | undefined}): Content_OperatorAction {
        return new Content_OperatorAction(
            obj.instructions,
            obj.note
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_OperatorAction.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Content_OperatorAction.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Content]#OperatorAction'
    public baboonTypeIdentifier() {
        return Content_OperatorAction.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_OperatorAction.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_OperatorAction.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_OperatorAction.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_OperatorAction.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_OperatorAction_JsonCodec {
        return Content_OperatorAction_JsonCodec.instance
    }
}

export class Content_OperatorAction_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_OperatorAction): unknown {
        if (this !== Content_OperatorAction_JsonCodec.lazyInstance.value) {
          return Content_OperatorAction_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "instructions": value.instructions,
            "note": value.note === undefined ? null : value.note,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_OperatorAction {
        if (this !== Content_OperatorAction_JsonCodec .lazyInstance.value) {
            return Content_OperatorAction_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_OperatorAction (
            obj["instructions"] as string,
            obj["note"] === undefined || obj["note"] === null ? undefined : obj["note"] === undefined || obj["note"] === null ? undefined : obj["note"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_OperatorAction_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Content_OperatorAction_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Content]#OperatorAction'
    public baboonTypeIdentifier() {
        return Content_OperatorAction_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_OperatorAction_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_OperatorAction_JsonCodec())
    public static get instance(): Content_OperatorAction_JsonCodec {
        return Content_OperatorAction_JsonCodec.lazyInstance.value
    }
}

export class Content_Answer implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#Content]#Answer' as const;
    private readonly _text: string | undefined;

    constructor(text: string | undefined) {
        this._text = text
    }

    public get text(): string | undefined {
        return this._text;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text !== undefined ? this._text : undefined
        };
    }

    public with(overrides: {text?: string | undefined}): Content_Answer {
        return new Content_Answer(
            'text' in overrides ? overrides.text! : this._text
        );
    }

    public static fromPlain(obj: {text: string | undefined}): Content_Answer {
        return new Content_Answer(
            obj.text
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Answer.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Content_Answer.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Content]#Answer'
    public baboonTypeIdentifier() {
        return Content_Answer.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Answer.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Answer.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Answer.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Answer.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Answer_JsonCodec {
        return Content_Answer_JsonCodec.instance
    }
}

export class Content_Answer_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Answer): unknown {
        if (this !== Content_Answer_JsonCodec.lazyInstance.value) {
          return Content_Answer_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text === undefined ? null : value.text,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Answer {
        if (this !== Content_Answer_JsonCodec .lazyInstance.value) {
            return Content_Answer_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Answer (
            obj["text"] === undefined || obj["text"] === null ? undefined : obj["text"] === undefined || obj["text"] === null ? undefined : obj["text"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Answer_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Content_Answer_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#Content]#Answer'
    public baboonTypeIdentifier() {
        return Content_Answer_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Answer_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Answer_JsonCodec())
    public static get instance(): Content_Answer_JsonCodec {
        return Content_Answer_JsonCodec.lazyInstance.value
    }
}


export class Content_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content): unknown {
        if (this !== Content_JsonCodec.lazyInstance.value) {
          return Content_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Content_Question) {
                return { "Question": Content_Question_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_OperatorAction) {
                return { "OperatorAction": Content_OperatorAction_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Answer) {
                return { "Answer": Content_Answer_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content {
        if (this !== Content_JsonCodec .lazyInstance.value) {
            return Content_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Question": return Content_Question_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "OperatorAction": return Content_OperatorAction_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Answer": return Content_Answer_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Content_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Content'
    public baboonTypeIdentifier() {
        return Content_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_JsonCodec())
    public static get instance(): Content_JsonCodec {
        return Content_JsonCodec.lazyInstance.value
    }
}